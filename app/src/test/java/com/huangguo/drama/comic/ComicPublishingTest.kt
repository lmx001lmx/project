package com.huangguo.drama.comic

import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.NovelAgentComicToolExecutor
import com.huangguo.drama.agent.ToolExecutionContext
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.media.StorageSpaceGuard
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicPublishingTest {
    @get:Rule val temp = TemporaryFolder()

    private fun chapter(store: ComicBookStore, id: String, number: Int = 1): ComicChapter {
        val panels = (0..2).map { index ->
            ComicPanel(id = "${id}_p$index", panelIndex = index, visualPrompt = "雨夜街道 $index",
                status = ComicPanelStatus.READY,
                imagePath = writeComicTestPng(File(store.chapterMediaDir("project", id), "p$index.png")).path)
        }
        return store.saveChapter(ComicChapter(id, "project", number, "雨夜", format = ComicFormat.MANGA_PAGE,
            panels = panels, pages = listOf(ComicPage(0, ComicPageLayoutTemplate.HERO_TOP_3, panels.map { it.id }))))
    }

    @Test fun deletedBibleEntriesStayDeletedWhenAssetsAreSeededAgain() {
        val store = ComicBibleStore(temp.root)
        val actor = CharacterAsset("c", "project", " Mei ", "主角", "长发", "白衣")
        val scene = SceneAsset("s", "project", " 江边 ", "堤岸")
        val original = store.loadOrSeedFromAssets("project",
            listOf(actor, actor.copy(id = "c2", name = "MEI")), listOf(scene, scene.copy(id = "s2")))
        assertEquals("Mei", original.characters.single().characterName)
        assertEquals("江边", original.scenes.single().sceneName)
        store.saveEditedBible(original.withoutCharacter("mei").withoutScene("江边"))
        val reopened = ComicBibleStore(temp.root).loadOrSeedFromAssets("project",
            listOf(actor, actor.copy(id = "c3", name = "安")), listOf(scene, scene.copy(id = "s3", name = "客厅")))
        assertEquals("安", reopened.characters.single().characterName)
        assertEquals("客厅", reopened.scenes.single().sceneName)
    }

    @Test fun insertionPreservesPanelOrderAndRejectsStaleDraft() {
        val store = ComicBookStore(temp.root)
        val before = chapter(store, "first")
        val panel = ComicPanel("insert", 1, visualPrompt = "人物回头")
        val after = checkNotNull(store.addPanel("project", before.id, panel, 1, before))
        assertEquals(listOf("first_p0", "insert", "first_p1", "first_p2"), after.panels.map { it.id })
        assertEquals(after.panels.map { it.id }, after.checkedPages().flatMap { it.panelIds })
        assertTrue(after.pages.all { it.panelIds.size <= it.layoutTemplate.panelCount })
        assertEquals(ComicPanelStatus.PENDING, after.panels[1].status)
        assertTrue(runCatching { store.addPanel("project", before.id, panel.copy(id = "stale"), 1, before) }.isFailure)
        assertTrue(runCatching { store.addPanel("project", before.id, panel.copy(id = "out"), 100, after) }.isFailure)
        assertEquals(after, store.loadChapter("project", before.id))
    }

    @Test
    @Config(sdk = [28, 35])
    fun zipDeliveriesTrackReadingOrderAndRejectChangedSourcesOrTampering() {
        val context = RuntimeEnvironment.getApplication()
        val store = ComicBookStore(context.filesDir)
        if (Build.VERSION.SDK_INT < 29) shadowOf(context).grantPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val first = store.saveChapter(chapter(store, "start").copy(parentChapterNumber = 1, subEpisodeIndex = 1, subEpisodeTotal = 2))
        val next = store.saveChapter(chapter(store, "next").copy(parentChapterNumber = 1, subEpisodeIndex = 2, subEpisodeTotal = 2))
        val last = chapter(store, "last", 101)
        val input = listOf(last, next, first)
        val dir = File(context.filesDir, "agent_comics/project/exports_center").apply { mkdirs() }
        val renderer = ComicPageRenderer()
        val config = ComicBookPublishConfig(exportWidthPx = 480)
        val files = listOf(
            ComicPublishExporter.exportUnletteredZip(input, renderer, File(dir, "raw.zip"), config),
            ComicPublishExporter.exportLayeredZip(input, renderer, File(dir, "layers.zip"), config),
            ComicPublishExporter.exportPlatformRenamedPanelsZip(input, renderer, File(dir, "flat.zip"), config),
            ComicPublishExporter.exportPlatformRenamedPanelsZip(input, renderer, File(dir, "strips.zip"),
                config.copy(maxStripHeightPx = 2048, exportFormat = ComicExportFormat.JPEG), asWebtoon = true),
            ComicPublishExporter.exportEditableProjectBundle("project", store, File(dir, "book.hgcomic.zip"))
        )
        assertEquals(ComicPublishManifest.ACTION_WEBTOON_ZIP, ComicPublishManifest.readManifest(files[3])!!.action)
        java.util.zip.ZipFile(files[3]).use { zip ->
            for (index in 1..3) assertNotNull(zip.getEntry("ch00${index}_p001.jpg"))
            for (entry in zip.entries()) {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                zip.getInputStream(entry).use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                assertEquals(480, bounds.outWidth)
                assertTrue(bounds.outHeight in 1..2048)
            }
        }
        for ((index, file) in files.withIndex()) {
            assertEquals("application/zip", ComicShareHelper.resolveComicMimeType(file.name))
            assertTrue(file.name, ComicShareHelper.isSafeExportFile(file))
            assertEquals(listOf("start", "next", "last"), ComicPublishManifest.readManifest(file)!!.sourceChapterIds)
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = shadowOf(context.contentResolver)
                resolver.setNextDatabaseIdForInserts(index)
                val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, (index + 1).toString())
                val output = ByteArrayOutputStream()
                resolver.registerOutputStream(uri, output)
                assertEquals(uri.toString(), ComicShareHelper.saveDocumentToDownloads(context, file).getOrThrow())
                val values = resolver.insertStatements.last().contentValues
                assertEquals("application/zip", values.getAsString(MediaStore.Downloads.MIME_TYPE))
                assertEquals(file.name, values.getAsString(MediaStore.Downloads.DISPLAY_NAME))
                assertEquals("1", values.getAsString(MediaStore.Downloads.IS_PENDING))
                assertEquals("0", resolver.updateStatements.last().contentValues.getAsString(MediaStore.Downloads.IS_PENDING))
                assertTrue(file.readBytes().contentEquals(output.toByteArray()))
            } else {
                val delivered = File(ComicShareHelper.saveDocumentToDownloads(context, file).getOrThrow())
                assertEquals(file.name, delivered.name)
                assertEquals("HuangguoComic", delivered.parentFile?.name)
                assertTrue(file.readBytes().contentEquals(delivered.readBytes()))
            }
        }
        java.util.zip.ZipFile(files[2]).use { zip ->
            assertEquals(3, zip.size())
            for (index in 1..3) assertNotNull(zip.getEntry("ch00${index}_p001.png"))
        }
        files.first().appendText("tampered")
        assertFalse(ComicShareHelper.isSafeExportFile(files.first()))
        assertTrue(ComicShareHelper.saveDocumentToDownloads(context, files.first()).isFailure)
        ComicBibleStore(context.filesDir).saveBible(ComicBibleState("project", seriesSeed = 9L))
        assertFalse(ComicShareHelper.isSafeExportFile(files.last()))
        assertTrue(ComicShareHelper.isSafeExportFile(files[1]))
        store.renameChapter("project", first.id, "已修订")
        assertTrue(files.none(ComicShareHelper::isSafeExportFile))
    }

    @Test fun editableBackupRejectsADamagedLibraryInsteadOfSilentlyOmittingIt() {
        val store = ComicBookStore(temp.root)
        chapter(store, "first")
        val dir = File(temp.root, "agent_comics/project")
        val bundle = File(temp.root, "backup.hgcomic.zip")
        val bible = File(dir, "comic_bible.json").apply { writeText("{") }
        fun backup() = runCatching { ComicPublishExporter.exportEditableProjectBundle("project", store, bundle) }
        assertTrue(backup().isFailure)
        assertTrue(bible.delete())
        File(dir, "damaged/chapter.json").apply { parentFile!!.mkdirs(); writeText("{") }
        assertTrue(backup().isFailure)
        assertFalse(bundle.exists())
    }

    @Test fun incompleteBundlesAndLateBibleFailuresLeaveTheDestinationIntact() {
        val source = ComicBookStore(temp.newFolder("source"))
        val original = chapter(source, "original")
        ComicBibleStore(source.rootFilesDir).saveBible(ComicBibleState("project", characters = listOf(
            ComicCharacterBibleEntry("小雨", frontPortraitPath = original.panels.first().imagePath))))
        val complete = ComicPublishExporter.exportEditableProjectBundle("project", source, File(temp.root, "full.zip"))
        val target = ComicBookStore(temp.newFolder("destination"))
        val kept = chapter(target, "kept")
        val bible = File(target.rootFilesDir, "agent_comics/project/comic_bible.json").apply { writeText("{") }
        fun files() = target.rootFilesDir.walkTopDown().filter { it.isFile }.associate { it.path to it.readBytes().toList() }
        val before = files()
        fun reject(zip: File) {
            assertTrue(runCatching { ComicPublishExporter.importEditableProjectBundle(zip, "project", target) }.isFailure)
            assertEquals(before, files())
            assertEquals(kept, target.listChapters("project").single())
        }
        reject(complete) // The last merge fails after chapter publication, so records and staged media must roll back.
        assertTrue(bible.delete())
        val clean = files()
        val cancelled = runCatching {
            ComicPublishExporter.importEditableProjectBundle(complete, "project", target) {
                if (target.listChapters("project").size > 1) throw kotlinx.coroutines.CancellationException("取消安装")
            }
        }.exceptionOrNull()
        assertTrue(cancelled is kotlinx.coroutines.CancellationException)
        assertEquals(clean, files())
        assertEquals(kept, target.listChapters("project").single())
        for (legacy in listOf(false, true)) {
            val broken = File(temp.root, "broken-$legacy.zip")
            ZipFile(complete).use { input ->
                ZipOutputStream(broken.outputStream()).use { out ->
                    for (entry in input.entries()) {
                        if (entry.name.endsWith("/p1.png") || (legacy && entry.name == "bundle_index.json")) continue
                        out.putNextEntry(ZipEntry(entry.name))
                        input.getInputStream(entry).use { it.copyTo(out) }
                        out.closeEntry()
                    }
                }
            }
            assertTrue(runCatching { ComicPublishExporter.importEditableProjectBundle(broken, "project", target) }.isFailure)
            assertEquals(clean, files())
        }
    }

    @Test fun siblingEditionsAreNotDestinationConflictsOnACleanRestore() {
        val source = ComicBookStore(temp.newFolder("editions"))
        val original = chapter(source, "first")
        val branch = source.branchEdition(original)
        val bundle = ComicPublishExporter.exportEditableProjectBundle("project", source, File(temp.root, "editions.zip"))
        val target = ComicBookStore(temp.newFolder("restored"))
        assertEquals(2, ComicPublishExporter.importEditableProjectBundle(bundle, "dest", target, ComicImportConflictPolicy.FAIL))
        val restored = target.listChapters("dest")
        assertEquals(original.id, restored.single { it.isPrimaryEdition }.id)
        assertTrue(restored.single { it.isPrimaryEdition }.createdAtMs != original.createdAtMs)
        assertEquals(branch.id, restored.single { !it.isPrimaryEdition }.id)
        assertTrue(restored.all { it.lastProductionBatchId.isBlank() })
    }

    @Test fun importedEditionsRetainIndependentHistoryCandidatesAndBibleAfterSourceRemoval() {
        val device = temp.newFolder("deviceA")
        val source = ComicBookStore(device)
        val first = chapter(source, "first")
        fun asset(folder: String, marker: Int) = writeComicTestPng(File(device, "$folder/ref.png").apply {
            parentFile!!.mkdirs()
        }, marker).absolutePath
        val history = asset("history", 4)
        val candidate = asset("candidate", 5)
        source.updatePanel("project", first.id, first.panels.first().id) {
            it.copy(historyImagePaths = listOf(history), candidates = listOf(ComicPanelCandidate("choice", candidate)))
        }
        ComicBibleStore(device).saveBible(ComicBibleState("project", characters = listOf(
            ComicCharacterBibleEntry("沈砚", frontPortraitPath = asset("portrait", 6), outfits = listOf(
                ComicCharacterOutfit("old", "旧装", referenceImagePath = asset("old", 7)),
                ComicCharacterOutfit("new", "新装", referenceImagePath = asset("new", 8))
            ))), scenes = listOf(ComicSceneBibleEntry("长街", primaryRefPath = asset("street", 9)))))
        val bundle = ComicPublishExporter.exportEditableProjectBundle("project", source, File(temp.root, "transfer.hgcomic.zip"))
        assertTrue(device.deleteRecursively())
        val other = temp.newFolder("deviceB")
        val target = ComicBookStore(other)
        assertEquals(1, ComicPublishExporter.importEditableProjectBundle(bundle, "dest", target))
        val imported = target.listChapters("dest").single()
        val refs = checkNotNull(ComicBibleStore(other).loadBible("dest")).allMediaPaths()
        assertEquals(4, refs.size)
        for (path in imported.mediaPaths() + refs) {
            assertTrue(File(path).toPath().startsWith(other.toPath()))
            assertTrue(ComicExporter.isDecodableImage(File(path)))
        }
        val panel = imported.panels.first()
        val chosen = checkNotNull(target.selectPanelCandidate("dest", imported.id, panel.id, "choice", imported))
        assertEquals(panel.candidates.single().imagePath, chosen.panels.first().imagePath)
        val old = panel.historyImagePaths.single()
        val restored = checkNotNull(target.revertPanelRevision("dest", imported.id, panel.id, old, chosen))
        assertEquals(old, restored.panels.first().imagePath)
        val bibleStore = ComicBibleStore(other)
        val local = bibleStore.saveBible(ComicBibleState("dest", seriesSeed = 33L,
            characters = listOf(ComicCharacterBibleEntry("沈砚", hairSpec = "白发")),
            scenes = listOf(ComicSceneBibleEntry("长街", layoutSpec = "青石桥"))))
        assertEquals(1, ComicPublishExporter.importEditableProjectBundle(bundle, "dest", target))
        val merged = checkNotNull(bibleStore.loadBible("dest"))
        assertEquals(local, merged.copy(updatedAtMs = local.updatedAtMs))
        val editions = target.listChapters("dest")
        assertEquals(restored.id, editions.single { it.isPrimaryEdition }.id)
        assertTrue(editions.single { !it.isPrimaryEdition }.mediaPaths().intersect(restored.mediaPaths().toSet()).isEmpty())
    }

    @Test fun publicationRequiresCompleteSlotsAndCurrentQualityEvenWithOldImageConsent() = runTest {
        val store = ComicBookStore(temp.root)
        val first = chapter(store, "split").copy(parentChapterNumber = 1, subEpisodeIndex = 1, subEpisodeTotal = 2)
        fun errors(vararg chapters: ComicChapter) = ComicPublishPreflightChecker.checkChapters(chapters.toList())
            .filter { it.severity == ComicPreflightSeverity.ERROR }.map { it.code }
        assertTrue("MISSING_SUB_EPISODES" in errors(first))
        assertTrue("DUPLICATE_CHAPTER_NUMBER" in errors(first, first.copy(id = "other")))
        assertTrue(errors(first, first.copy(id = "next", subEpisodeIndex = 2)).isEmpty())
        val stale = store.saveChapter(first.copy(panels = first.panels.map { it.copy(needsRedraw = true) }))
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("unexpected draw") })
        assertTrue(runCatching { pipeline.composeAndExportChapter("project", stale.id) }.isFailure)
        val approved = pipeline.composeAndExportChapter("project", stale.id, allowOldImages = true)
        assertTrue(approved.panels.all { it.needsRedraw })
        assertTrue(approved.exportPaths().isNotEmpty())
        for (invalid in listOf(approved.copy(enableQualityGate = true), approved.copy(truncated = true))) {
            assertTrue(runCatching { ComicPublishPreflightChecker.requireReady(listOf(invalid),
                allowOldImages = true, completeSelection = false) }.isFailure)
        }
    }

    @Test fun unchangedEditorActionsPreserveRedoAndDrawingChangesInvalidateCandidates() {
        val store = ComicBookStore(temp.root)
        val original = chapter(store, "editor")
        val panel = original.panels.first().copy(qualityStatus = ComicQualityStatus.VISION_PASSED, qualityScore = 86,
            candidates = listOf(ComicPanelCandidate("a", original.panels.last().imagePath)))
        val beforeReview = panel.copy(qualityStatus = ComicQualityStatus.VISION_ERROR, qualityScore = 0)
        val lettered = panel.mergeEditorDraft(beforeReview, beforeReview.copy(bubbles = listOf(ComicSpeechBubble("b", text = "雨停了。"))))
        assertEquals("雨停了。", lettered.bubbles.single().text)
        assertEquals(ComicQualityStatus.VISION_PASSED, lettered.qualityStatus)
        assertEquals(panel.candidates, lettered.candidates)
        assertEquals(86, lettered.qualityScore)
        val altered = lettered.mergeEditorDraft(lettered, lettered.copy(cameraAngle = "远景"))
        assertTrue(altered.needsRedraw && altered.candidates.isEmpty())
        assertTrue(runCatching { altered.mergeEditorDraft(lettered, lettered.copy(cameraAngle = "俯拍")) }.isFailure)
        assertEquals(ComicQualityStatus.NOT_CHECKED, altered.qualityStatus)
        assertFalse(altered.canInspectDrawing())
        assertEquals(ComicRetryCategory.NEEDS_REDRAW, altered.copy(status = ComicPanelStatus.FAILED).retryCategory())
        val awaiting = panel.copy(status = ComicPanelStatus.FAILED, imagePath = "")
        assertEquals(ComicRetryCategory.UNSELECTED, awaiting.retryCategory())
        assertFalse(awaiting.canInspectDrawing())
        store.updatePanel("project", original.id, panel.id) { lettered }
        val undo = checkNotNull(store.undoChapter("project", original.id))
        assertEquals(undo, store.applyBubbleStyleToChapter("project", original.id, 1.0f, null))
        assertEquals(undo, store.updatePageAdvancedLayout("project", original.id, 0, undo.pages.first().layoutTemplate))
        assertTrue(runCatching { store.applyBubbleStyleToChapter("project", original.id, Float.NaN, null) }.isFailure)
        assertEquals(lettered, store.redoChapter("project", original.id)!!.panels.first())
    }

    @Test fun publicationDefaultsSurviveReloadAndInvalidateExportsWithoutImageCalls() = runTest {
        val store = ComicBookStore(temp.root)
        val source = chapter(store, "cover")
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("Unexpected image request") })
        val original = pipeline.composeAndExportChapter("project", source.id, exportCbz = true)
        val configured = checkNotNull(store.updatePublicationSettings("project", source.id, " 清风 ", true, original))
        assertTrue(configured.contentVersion > original.contentVersion)
        assertTrue(configured.exportPaths().isEmpty())
        assertEquals(original.panels.map { it.imagePath }, configured.panels.map { it.imagePath })
        assertEquals("清风", ComicBookStore(temp.root).loadChapter("project", source.id)?.authorName)
        val exported = pipeline.composeAndExportChapter("project", source.id, exportCbz = true)
        assertTrue(exported.includeCoverPage)
        assertTrue(exported.exportedCoverPath.isNotBlank())
        assertTrue(ComicExporter.isDecodableImage(File(exported.exportedCoverPath)))
        assertTrue(ComicShareHelper.isSafeExportFile(File(exported.exportedCbzPath)))
        assertTrue(runCatching { store.updatePublicationSettings("project", source.id, "过期", false, original) }.isFailure)
    }

    @Test fun historyRestoreKeepsCurrentTextAndAllowsReturningToPreviousImage() {
        val store = ComicBookStore(temp.root)
        val initial = chapter(store, "history")
        val panel = initial.panels.first()
        val history = writeComicTestPng(File(store.chapterMediaDir("project", initial.id), "old.png"), 7)
        val before = checkNotNull(store.updatePanel("project", initial.id, panel.id) {
            it.copy(historyImagePaths = listOf(history.path), qualityStatus = ComicQualityStatus.VISION_PASSED,
                qualityScore = 95, bubbles = listOf(ComicSpeechBubble("speech", text = "保留当前对白")))
        })
        val restored = checkNotNull(store.revertPanelRevision("project", initial.id, panel.id, history.path, before))
        val current = restored.panels.first()
        assertEquals(history.path, current.imagePath)
        assertEquals(panel.revision + 1, current.revision)
        assertEquals(before.panels.first().bubbles, current.bubbles)
        assertEquals(before.panels.first().visualPrompt, current.visualPrompt)
        assertEquals(ComicQualityStatus.NOT_CHECKED, current.qualityStatus)
        assertTrue(panel.imagePath in current.historyImagePaths)
        assertTrue(restored.contentVersion > before.contentVersion)
        assertTrue(runCatching { store.revertPanelRevision("project", initial.id, panel.id, panel.imagePath, before) }.isFailure)
        assertNotNull(store.revertPanelRevision("project", initial.id, panel.id, panel.imagePath, restored))
    }

    @Test fun primaryOnlyExportRejectsAnEditionSwitchBeforeComposition() = runTest {
        val store = ComicBookStore(temp.root)
        val primary = chapter(store, "original")
        val branch = store.branchEdition(primary)
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("Unexpected image request") })
        val executor = NovelAgentComicToolExecutor(null, null, store, pipeline)
        val context = ToolExecutionContext(sessionId = "session", projectId = "project", approvalPolicy = AgentApprovalPolicy(),
            spentCny = 0.0, onStatusUpdate = { store.setPrimaryEdition("project", branch.id, branch) })
        val result = executor.execute("export_comic_omnibus", """{"primary_only":true,"title":"第一卷"}""", context)
        assertFalse(result.ok)
        assertTrue(result.artifactPaths.isEmpty())
        assertEquals(branch.id, store.listChapters("project").single { it.isPrimaryEdition }.id)
        assertTrue(store.listChapters("project").all { it.exportPaths().isEmpty() })
    }

    @Test fun publicationPreflightKeepsTheOriginalEditionAndWholeBookSelection() {
        val store = ComicBookStore(temp.root)
        val original = chapter(store, "initial")
        val branch = store.branchEdition(original)
        val book = ComicPublicationSelection(listOf(original), allPrimaries = true)
        val manual = ComicPublicationSelection(listOf(branch))
        fun library() = store.archiveChapters("project")
        assertEquals(original, book.resolve(library()).single())
        assertEquals(branch, manual.resolve(library()).single())
        val second = chapter(store, "next", 2)
        assertTrue(runCatching { book.resolve(library()) }.isFailure)
        assertEquals(branch, manual.reload(store, "project").single())
        assertTrue(runCatching { manual.reload(store, "other") }.isFailure)
        val updatedBook = ComicPublicationSelection(listOf(original, second), allPrimaries = true)
        store.setPrimaryEdition("project", branch.id, branch)
        assertTrue(runCatching { updatedBook.reload(store, "project") }.isFailure)
        assertTrue(runCatching { manual.resolve(library()) }.isFailure)
    }

    @Test fun delayedOmnibusDeliveryRechecksOnlyWholeBookMembership() = runTest {
        val store = ComicBookStore(temp.root)
        chapter(store, "one", 1)
        chapter(store, "two", 2)
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("Unexpected image request") })
        val executor = NovelAgentComicToolExecutor(null, null, store, pipeline)
        val context = ToolExecutionContext(sessionId = "s", projectId = "project", approvalPolicy = AgentApprovalPolicy(), spentCny = 0.0)
        suspend fun export(selection: String): File {
            val result = executor.execute("export_comic_omnibus",
                """{$selection,"title":"选集","export_pdf":false,"export_cbz":true}""", context)
            assertTrue(result.summary, result.ok)
            return File(result.artifactPaths.single())
        }
        val book = export(""""primary_only":true""")
        val manual = export(""""chapter_ids":["one","two"]""")
        assertTrue(store.currentOmnibusPageCount(book) != null)
        chapter(store, "three", 3)
        val reopened = ComicBookStore(temp.root)
        assertNull(reopened.currentOmnibusPageCount(book))
        assertTrue(reopened.currentOmnibusPageCount(manual) != null)
    }

    @Test fun wholeBookPublicationPreservesCustomBindingOrderAndOnlyRequestedFormat() = runTest {
        val store = ComicBookStore(temp.root)
        val first = chapter(store, "one", 1)
        val second = chapter(store, "two", 2)
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("Unexpected image request") })
        val result = pipeline.composeOmnibusExport(
            projectId = "project", chapterIds = listOf(second.id, first.id), omnibusTitle = "选集",
            exportPdf = false, exportCbz = true, includeCoverAndToc = false,
            expectedChapters = listOf(first, second), allPrimaries = true
        )
        assertTrue(result.exportedPdfPath.isBlank())
        val cbz = File(result.exportedCbzPath)
        assertTrue(ComicShareHelper.isSafeExportFile(cbz))
        val manifest = File(cbz.parentFile, "${cbz.nameWithoutExtension}.json")
        val saved = Json.decodeFromString(ComicOmnibusManifest.serializer(), manifest.readText())
        assertEquals(listOf(second.id, first.id), saved.sources.map { it.chapterId })
    }

    @Test fun omnibusToolExportsInRequestedOrderAndRefusesStaleOrUnlistedArtifacts() = runTest {
        val store = ComicBookStore(temp.root)
        val first = chapter(store, "one", 1)
        val second = chapter(store, "two", 2)
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("Unexpected image request") })
        val executor = NovelAgentComicToolExecutor(null, null, store, pipeline)
        val context = ToolExecutionContext(sessionId = "session", projectId = "project", approvalPolicy = AgentApprovalPolicy(), spentCny = 0.0)
        val result = executor.execute("export_comic_omnibus",
            """{"chapter_ids":["two","one"],"title":"第一卷","export_pdf":true,"export_cbz":true}""", context)
        assertTrue(result.summary, result.ok)
        assertEquals(2, result.artifactPaths.size)
        val files = result.artifactPaths.map(::File)
        assertTrue(files.all(ComicShareHelper::isSafeExportFile))
        val manifest = File(files.first().parentFile, "${files.first().nameWithoutExtension}.json")
        val saved = Json.decodeFromString(ComicOmnibusManifest.serializer(), manifest.readText())
        assertEquals(listOf(second.id, first.id), saved.sources.map { it.chapterId })
        val unlisted = File(files.first().parentFile, "copied.cbz")
        files.single { it.extension == "cbz" }.copyTo(unlisted)
        assertFalse(ComicShareHelper.isSafeExportFile(unlisted))
        val duplicate = executor.execute("export_comic_omnibus",
            """{"chapter_ids":["one","one"],"title":"重复"}""", context)
        assertFalse(duplicate.ok)
        val none = executor.execute("export_comic_omnibus",
            """{"chapter_ids":["one"],"title":"无格式","export_pdf":false,"export_cbz":false}""", context)
        assertFalse(none.ok)
        store.renameChapter("project", first.id, "修改后的章节")
        assertTrue(files.none(ComicShareHelper::isSafeExportFile))
        assertTrue(files.all(File::exists))
        assertNull(store.currentOmnibusPageCount(files.first()))
    }

    @Test fun agentCanInsertRestoreAndSetPublicationWithoutGeneratingImages() = runTest {
        val store = ComicBookStore(temp.root)
        val source = chapter(store, "edit")
        val old = writeComicTestPng(File(store.chapterMediaDir("project", source.id), "old.png"), 2)
        store.updatePanel("project", source.id, source.panels.first().id) { it.copy(historyImagePaths = listOf(old.path)) }
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("Unexpected image request") })
        val executor = NovelAgentComicToolExecutor(null, null, store, pipeline)
        val context = ToolExecutionContext(sessionId = "session", projectId = "project", approvalPolicy = AgentApprovalPolicy(), spentCny = 0.0)
        val settings = executor.execute("edit_comic_structure",
            """{"chapter_id":"edit","action":"update_publication","author_name":"清风","include_cover_page":true}""", context)
        assertTrue(settings.summary, settings.ok)
        val insert = executor.execute("edit_comic_structure",
            """{"chapter_id":"edit","action":"insert_panel","insert_at":2,"visual_prompt":"主角回头","character_names":["沈砚"]}""", context)
        assertTrue(insert.summary, insert.ok)
        val details = executor.execute("get_comic_chapter", """{"chapter_id":"edit"}""", context)
        assertTrue(details.payloadJson.contains("history_index"))
        assertEquals("清风", Json.parseToJsonElement(details.payloadJson).jsonObject["author_name"]?.jsonPrimitive?.content)
        val restored = executor.execute("edit_comic_structure",
            """{"chapter_id":"edit","action":"restore_panel_image","panel_index":1,"history_index":1}""", context)
        assertTrue(restored.summary, restored.ok)
        assertEquals(old.path, store.loadChapter("project", source.id)?.panels?.first()?.imagePath)
        assertEquals(4, store.loadChapter("project", source.id)?.panels?.size)
    }

    @Test fun insertionIntoGroupedStripPagesKeepsReadingOrder() {
        val store = ComicBookStore(temp.root)
        val source = chapter(store, "strip")
        val strip = store.saveChapter(source.copy(format = ComicFormat.WEBTOON_STRIP,
            pages = listOf(ComicPage(0, ComicPageLayoutTemplate.STRIP_VERTICAL, source.panels.map { it.id }))))
        val updated = checkNotNull(store.addPanel("project", strip.id,
            ComicPanel("inserted", 1, visualPrompt = "回头"), 1, strip))
        assertEquals(listOf("strip_p0", "inserted", "strip_p1", "strip_p2"), updated.pages.flatMap { it.panelIds })
        assertEquals(updated.panels.map { it.id }, updated.pages.flatMap { it.panelIds })
        assertEquals(listOf(0, 1, 2, 3), updated.panels.map { it.pageIndex })
    }

    @Test fun replacePanelImageFromFileAppendsHistoryInvalidatesExportsAndRejectsStaleDraft() {
        val store = ComicBookStore(temp.root)
        val initial = chapter(store, "replace_gal")
        val panel = initial.panels.first().let { p ->
            checkNotNull(store.updatePanel("project", initial.id, p.id) {
                it.copy(
                    qualityScore = 92,
                    qualityStatus = ComicQualityStatus.VISION_PASSED,
                    bubbles = listOf(ComicSpeechBubble("b1", text = "保持原台词"))
                )
            })
        }
        val picked = writeComicTestPng(temp.newFile("gallery_pick.png"), 9)
        val updated = checkNotNull(
            store.replacePanelImageFromFile("project", initial.id, panel.panels.first().id, picked, expectedChapter = panel)
        )
        val newPanel = updated.panels.first()
        assertEquals(panel.panels.first().revision + 1, newPanel.revision)
        assertEquals(panel.panels.first().bubbles, newPanel.bubbles)
        assertEquals(ComicQualityStatus.NOT_CHECKED, newPanel.qualityStatus)
        assertEquals(0, newPanel.qualityScore)
        assertTrue(panel.panels.first().imagePath in newPanel.historyImagePaths)
        assertTrue(ComicExporter.isDecodableImage(File(newPanel.imagePath)))
        assertTrue(updated.contentVersion > panel.contentVersion)

        // Stale draft or corrupt file must be rejected
        assertTrue(runCatching {
            store.replacePanelImageFromFile("project", initial.id, panel.panels.first().id, picked, expectedChapter = panel)
        }.isFailure)
        val broken = temp.newFile("broken.png").apply { writeText("not-a-png") }
        assertTrue(runCatching {
            store.replacePanelImageFromFile("project", initial.id, panel.panels.first().id, broken, expectedChapter = updated)
        }.isFailure)
    }

    @Test fun readingDirectionToggleInvalidatesExportsAndWorksViaAgentTool() = runTest {
        val store = ComicBookStore(temp.root)
        val initial = chapter(store, "dir_ch")
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("Unexpected render") })
        val exported = pipeline.composeAndExportChapter("project", initial.id, exportCbz = true)
        assertEquals(ComicReadingDirection.LTR, exported.readingDirection)
        assertTrue(exported.exportPaths().isNotEmpty())

        val executor = NovelAgentComicToolExecutor(null, null, store, pipeline)
        val context = ToolExecutionContext(sessionId = "s1", projectId = "project", approvalPolicy = AgentApprovalPolicy(), spentCny = 0.0)
        val res = executor.execute("edit_comic_structure",
            """{"chapter_id":"dir_ch","action":"update_reading_direction","reading_direction":"RTL"}""", context)
        assertTrue(res.summary, res.ok)
        val reloaded = checkNotNull(store.loadChapter("project", "dir_ch"))
        assertEquals(ComicReadingDirection.RTL, reloaded.readingDirection)
        assertTrue(reloaded.contentVersion > exported.contentVersion)
        assertTrue(reloaded.exportPaths().isEmpty())
        assertTrue(runCatching {
            store.updateReadingDirection("project", "dir_ch", ComicReadingDirection.LTR, expectedChapter = exported)
        }.isFailure)

        val adapted = executor.execute("adapt_comic_chapter",
            """{"chapter_number":2,"reading_direction":"RTL","enable_quality_gate":true,"custom_text":"暴雨夜主角推开门，轻声说「我回来了」。"}""", context)
        assertTrue(adapted.summary, adapted.ok)
        val ch2 = store.listChapters("project").single { it.chapterNumber == 2 }
        assertEquals(ComicReadingDirection.RTL, ch2.readingDirection)
        assertTrue(ch2.enableQualityGate)
    }

    @Test fun omnibusRejectsMixedDirectionsBeforeRenderingAndHonorsChangedBodySettings() = runTest {
        val store = ComicBookStore(temp.root)
        val page = chapter(store, "page")
        val strip = chapter(store, "strip", 2).let { original ->
            store.saveChapter(original.copy(format = ComicFormat.WEBTOON_STRIP, pages = emptyList(),
                readingDirection = ComicReadingDirection.RTL,
                panels = original.panels.map { it.copy(aspect = ComicPanelAspect.TALL_9_16) }))
        }
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("不应重新绘图") })
        suspend fun publish(config: ComicBookPublishConfig) = pipeline.composeOmnibusExport(
            "project", listOf(page.id, strip.id), "合订本", exportPdf = false, publishConfig = config)
        val mixed = ComicPublishPreflightChecker.checkChapters(listOf(page, strip))
        assertTrue(mixed.any { it.code == "MIXED_READING_DIRECTION" })
        val config = ComicBookPublishConfig(exportWidthPx = 480, maxStripHeightPx = 2048, exportFormat = ComicExportFormat.JPEG)
        assertTrue(runCatching { publish(config) }.exceptionOrNull()?.message.orEmpty().contains("阅读方向"))
        assertNull(store.loadChapter("project", page.id)?.exportedVersion)
        store.saveChapter(strip.copy(readingDirection = ComicReadingDirection.LTR))
        val first = publish(config)
        // The first image is a manga page. Each of the three tall panels needs its own strip.
        assertEquals(4, first.totalPageCount)
        ZipFile(first.exportedCbzPath).use { zip ->
            assertEquals(listOf("001.jpg", "002.jpg", "003.jpg", "004.jpg", "ComicInfo.xml"),
                zip.entries().toList().map { it.name })
        }
        first.sourceImagePaths.forEach { path ->
            val image = readComicTestImage(File(path))
            assertEquals(720, image.width)
            assertTrue(image.height in 1..2048)
        }
        val second = publish(config.copy(exportWidthPx = 800, maxStripHeightPx = 8192, exportFormat = ComicExportFormat.PNG))
        assertEquals(2, second.totalPageCount)
        second.sourceImagePaths.forEach { path ->
            assertTrue(path.endsWith(".png"))
            assertEquals(800, readComicTestImage(File(path)).width)
        }
        assertTrue(readComicTestImage(File(second.sourceImagePaths.last())).height > 2048)
    }

    @Test fun standardOmnibusUsesCustomCoverMetadataAndKeepsOnlyThreeArtifacts() = runTest {
        val store = ComicBookStore(temp.root)
        val first = chapter(store, "one", 1)
        val second = chapter(store, "two", 2)
        val coverMarker = 173
        val customCover = writeComicTestPng(File(temp.root, "custom_cover.png"), coverMarker)
        val config = ComicBookPublishConfig(
            seriesTitle = "标准合集",
            authorName = "清风",
            publisher = "黄果出版",
            volumeNumber = 2,
            synopsis = "雨夜追凶",
            copyrightNotice = "Copyright 2026 Huangguo",
            customCoverPath = customCover.absolutePath
        )
        var receivedCount = 0
        val frontCover = File(temp.root, "observed_cover.png")
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, _ -> error("Unexpected image request") },
            pdfExporter = { files, outputPdf, rightToLeft ->
                receivedCount = files.size
                // The front matter is intentionally removed with the staging directory after publication.
                files.first().copyTo(frontCover)
                ComicExporter.exportImagesToPdf(files, outputPdf, rightToLeft)
            }
        )
        val result = pipeline.composeOmnibusExport(
            projectId = "project",
            chapterIds = listOf(first.id, second.id),
            omnibusTitle = "标准合集",
            exportPdf = true,
            exportCbz = true,
            includeCoverAndToc = true,
            authorWatermark = "清风",
            publishConfig = config
        )
        assertEquals(4, result.totalPageCount)
        assertEquals(4, receivedCount)
        assertTrue(ComicExporter.isDecodableImage(frontCover))
        val coverImage = readComicTestImage(frontCover)
        val coverPixel = coverImage.getRGB(coverImage.width / 2, (coverImage.height * 0.36f).toInt())
        assertEquals(coverMarker, (coverPixel shr 16) and 0xFF)

        val pdf = File(result.exportedPdfPath)
        val cbz = File(result.exportedCbzPath)
        assertTrue(ComicShareHelper.isSafeExportFile(pdf))
        assertTrue(ComicShareHelper.isSafeExportFile(cbz))
        assertTrue(pdf.readText(Charsets.ISO_8859_1).contains("/Count 4"))
        ZipFile(cbz).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals(listOf("001.png", "002.png", "003.png", "004.png", "ComicInfo.xml"), names)
            val xml = zip.getInputStream(zip.getEntry("ComicInfo.xml")).bufferedReader().readText()
            assertTrue(xml.contains("<Title>标准合集</Title>"))
            assertTrue(xml.contains("<Series>标准合集</Series>"))
            assertTrue(xml.contains("<Volume>2</Volume>"))
            assertTrue(xml.contains("<Writer>清风</Writer>"))
            assertTrue(xml.contains("<Publisher>黄果出版</Publisher>"))
            assertTrue(xml.contains("<Summary>雨夜追凶</Summary>"))
            assertTrue(xml.contains("<PageCount>4</PageCount>"))
            assertTrue(xml.contains("Publisher: 黄果出版"))
            assertTrue(xml.contains("Copyright 2026 Huangguo"))
        }
        val manifest = File(pdf.parentFile, "${pdf.nameWithoutExtension}.json")
        assertEquals(setOf(pdf, cbz, manifest), pdf.parentFile?.listFiles()?.toSet())
        val saved = Json.decodeFromString(ComicOmnibusManifest.serializer(), manifest.readText())
        assertEquals(2, saved.frontMatterPageCount)
        assertEquals(listOf(first.id, second.id), saved.sources.map { it.chapterId })

        val brokenCover = File(temp.root, "broken_cover.png").apply { writeText("not-an-image") }
        assertTrue(runCatching {
            pipeline.composeOmnibusExport(
                projectId = "project",
                chapterIds = listOf(first.id, second.id),
                omnibusTitle = "无效封面",
                exportPdf = true,
                exportCbz = false,
                includeCoverAndToc = true,
                publishConfig = config.copy(customCoverPath = brokenCover.absolutePath)
            )
        }.isFailure)
    }

    @Test fun duplicateOrUnsafeZipEntriesAreRejectedByManifestAndImport() {
        fun findBytes(source: ByteArray, needle: ByteArray, start: Int): Int {
            outer@ for (i in start..source.size - needle.size) {
                for (j in needle.indices) if (source[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }

        val duplicate = File(temp.root, "duplicate.zip")
        ZipOutputStream(duplicate.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("media/x/a.png"))
            zip.write("one".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("media/x/b.png"))
            zip.write("two".toByteArray())
            zip.closeEntry()
        }
        val bytes = duplicate.readBytes()
        val from = "media/x/b.png".toByteArray(Charsets.UTF_8)
        val to = "media/x/a.png".toByteArray(Charsets.UTF_8)
        var cursor = 0
        var replacements = 0
        while (true) {
            val index = findBytes(bytes, from, cursor)
            if (index < 0) break
            to.copyInto(bytes, index)
            replacements++
            cursor = index + to.size
        }
        assertTrue("应替换本地文件头与中央目录中的重名条目", replacements >= 2)
        duplicate.writeBytes(bytes)

        val manifestError = runCatching { ComicPublishManifest.readZipEntries(duplicate) }.exceptionOrNull()
        assertTrue(manifestError is IllegalArgumentException)
        assertTrue(manifestError?.message.orEmpty().contains("重复"))
        val target = ComicBookStore(temp.newFolder("duplicate_target"))
        val importError = runCatching {
            ComicPublishExporter.importEditableProjectBundle(duplicate, "project", target)
        }.exceptionOrNull()
        assertTrue(importError is IllegalArgumentException)
        assertTrue(importError?.message.orEmpty().contains("重复条目"))

        val unsafe = File(temp.root, "unsafe.zip")
        ZipOutputStream(unsafe.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("../outside.png"))
            zip.write("evil".toByteArray())
            zip.closeEntry()
        }
        assertTrue(runCatching { ComicPublishManifest.readZipEntries(unsafe) }.isFailure)
        assertTrue(runCatching {
            ComicPublishExporter.importEditableProjectBundle(unsafe, "project", target)
        }.isFailure)
        val sanitized = ComicPublishManifest.sanitizeZipFileName("../../bad:name", "fallback")
        assertFalse(sanitized.contains(".."))
        assertFalse(sanitized.contains('/'))
        assertFalse(sanitized.contains(':'))
    }

    @Test fun importConflictFailPolicyThrowsWithoutLeavingAnySideEffects() {
        val source = ComicBookStore(temp.newFolder("conflict_source"))
        chapter(source, "incoming")
        val bundle = ComicPublishExporter.exportEditableProjectBundle("project", source, File(temp.root, "conflict.hgcomic.zip"))
        val targetRoot = temp.newFolder("conflict_target")
        val target = ComicBookStore(targetRoot)
        val kept = chapter(target, "kept")
        fun snapshot(): Map<String, List<Byte>> = targetRoot.walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(targetRoot).path to it.readBytes().toList() }
        val before = snapshot()
        val error = runCatching {
            ComicPublishExporter.importEditableProjectBundle(
                bundleZip = bundle,
                targetProjectId = "project",
                comicStore = target,
                conflictPolicy = ComicImportConflictPolicy.FAIL
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("导入冲突"))
        assertEquals(before, snapshot())
        assertEquals(listOf(kept), target.listChapters("project"))
    }

    @Test fun editableBundleKeepsPriorArchiveIfSourcesChangeWhilePacking() {
        for (source in listOf("chapter", "bible", "settings")) {
            val store = ComicBookStore(temp.newFolder(source))
            val original = chapter(store, "first")
            val bibleStore = ComicBibleStore(store.rootFilesDir)
            val bible = bibleStore.saveBible(ComicBibleState(projectId = "project", seriesSeed = 7L))
            val settings = ComicProductionSettings(maxBudgetCny = 5.0)
            store.saveProductionSettings("project", settings)
            val output = File(store.rootFilesDir, "agent_comics/project/exports_center/backup.hgcomic.zip")
            fun backup() = ComicPublishExporter.exportEditableProjectBundle("project", store, output)
            val previous = backup().readBytes()
            val manifest = ComicPublishManifest.readManifest(output)
            store.renameChapter("project", original.id, "第二版", original)
            val provider = StorageSpaceGuard.availableBytesProvider
            val failure = try {
                StorageSpaceGuard.availableBytesProvider = {
                    StorageSpaceGuard.availableBytesProvider = provider
                    when (source) {
                        "chapter" -> store.updatePanelBubbles("project", original.id, "first_p0",
                            listOf(ComicSpeechBubble("bubble", text = "别走")))
                        "bible" -> bibleStore.saveEditedBible(bible.copy(seriesSeed = 8L))
                        else -> store.saveProductionSettings("project", settings.copy(maxBudgetCny = 6.0))
                    }
                    Long.MAX_VALUE
                }
                runCatching { backup() }.exceptionOrNull()
            } finally {
                StorageSpaceGuard.availableBytesProvider = provider
            }
            assertEquals(source, "备份期间漫画或设定已修改，请重新导出", failure?.message)
            assertTrue(source, previous.contentEquals(output.readBytes()))
            assertEquals(source, manifest, ComicPublishManifest.readManifest(output))
            assertFalse(source, ComicShareHelper.isSafeExportFile(output))
            assertTrue(source, ComicShareHelper.isSafeExportFile(backup()))
        }
    }

    @Test fun editableBundleRejectsUnsafeProjectIdsAndEmptyProjects() {
        val sourceRoot = temp.newFolder("unsafe_source")
        val source = ComicBookStore(sourceRoot)
        chapter(source, "only")
        val safeBundle = ComicPublishExporter.exportEditableProjectBundle("project", source, File(temp.root, "safe.hgcomic.zip"))
        val target = ComicBookStore(temp.newFolder("unsafe_target"))
        for (badId in listOf("../escape", "a/b", "", "..", "bad id")) {
            assertTrue(runCatching {
                ComicPublishExporter.exportEditableProjectBundle(badId, source, File(temp.root, "bad-export.hgcomic.zip"))
            }.isFailure)
            assertTrue(runCatching {
                ComicPublishExporter.importEditableProjectBundle(safeBundle, badId, target)
            }.isFailure)
        }
        val emptySource = ComicBookStore(temp.newFolder("empty_source"))
        val emptyOut = File(temp.root, "empty.hgcomic.zip")
        assertTrue(runCatching {
            ComicPublishExporter.exportEditableProjectBundle("empty", emptySource, emptyOut)
        }.isFailure)
        assertFalse(emptyOut.exists())
    }

    @Test fun designOnlyBundleRollsBackEvenWhenTheFirstReaderIsNotTheChapterList() {
        val source = ComicBookStore(temp.newFolder("only_designs"))
        ComicBibleStore(source.rootFilesDir).saveBible(ComicBibleState("project", seriesSeed = 27))
        val file = File(source.rootFilesDir, "agent_comics/project/exports_center/bible.hgcomic.zip")
        ComicPublishExporter.exportEditableProjectBundle("project", source, file)
        assertTrue(ComicShareHelper.isSafeExportFile(file))
        val target = ComicBookStore(temp.newFolder("design_target"))
        assertEquals(0, ComicPublishExporter.importEditableProjectBundle(file, "dest", target))
        val bible = ComicBibleStore(target.rootFilesDir)
        assertEquals(27L, bible.loadBible("dest")?.seriesSeed)
        val root = File(target.rootFilesDir, "agent_comics")
        val settings = File(root, "dest/production_settings.json").apply { writeText("{}") }
        val installed = File(root, "dest/comic_bible.json")
        val journal = File(root, ".bundle_imports/dest/interrupted.json").apply { parentFile!!.mkdirs() }
        journal.writeText("""{"projectId":"dest","bibleFilePath":"${installed.path}","createdSettingsPath":"${settings.path}"}""")
        assertNull(bible.loadBible("dest"))
        assertFalse(settings.exists())
        assertFalse(journal.exists())
        // Never roll back a different project's records, even when one valid path comes first.
        journal.parentFile!!.mkdirs()
        settings.writeText("{}")
        val other = File(root, "other/production_settings.json").apply { parentFile!!.mkdirs(); writeText("{}") }
        journal.writeText("""{"projectId":"dest","createdPaths":["${other.path}","${settings.path}"]}""")
        assertTrue(runCatching { target.loadProductionSettings("dest") }.isFailure)
        assertTrue(settings.isFile && other.isFile && journal.isFile)
    }

    @Test fun editableTemplateRestoresOnlySavedSettingsAndInvalidatesStaleDeliveries() {
        val source = ComicBookStore(temp.newFolder("template_source"))
        val target = ComicBookStore(temp.newFolder("template_destination"))
        val dir = File(source.rootFilesDir, "agent_comics/project/exports_center")
        val settings = ComicProductionSettings(selectedCharacterNames = emptyList(), aspectOverride = null,
            maxBudgetCny = 13.5, draftOnly = true, splitUltraLongChapters = false)
        val changed = settings.copy(selectedCharacterNames = null, aspectOverride = ComicPanelAspect.ULTRAWIDE_21_9)
        source.saveProductionSettings("project", settings)
        fun backup(name: String) = ComicPublishExporter.exportEditableProjectBundle("project", source, File(dir, "$name.hgcomic.zip"))
        val first = backup("first")
        assertTrue(ComicShareHelper.isSafeExportFile(first))
        ZipFile(first).use { zip ->
            assertEquals(setOf("chapters.json", "production_settings.json", "bundle_index.json"),
                zip.entries().toList().map { it.name }.toSet())
        }
        assertEquals(0, ComicPublishExporter.importEditableProjectBundle(first, "restored", target))
        assertEquals(settings, target.loadProductionSettings("restored"))
        assertTrue(target.archiveChapters("restored").isEmpty())
        source.saveProductionSettings("project", changed)
        assertFalse(ComicShareHelper.isSafeExportFile(first))
        val second = backup("second")
        assertTrue(ComicShareHelper.isSafeExportFile(second))
        assertEquals(0, ComicPublishExporter.importEditableProjectBundle(second, "restored", target))
        assertEquals(settings, target.loadProductionSettings("restored"))
        assertEquals(0, ComicPublishExporter.importEditableProjectBundle(second, "other", target))
        assertEquals(changed, target.loadProductionSettings("other"))
        assertFalse(File(target.rootFilesDir, "comic_batches").exists())
        chapter(source, "new")
        assertFalse(ComicShareHelper.isSafeExportFile(second))
        val complete = backup("complete")
        val broken = File(temp.root, "missing-chapters.zip")
        ZipFile(complete).use { input ->
            ZipOutputStream(broken.outputStream()).use { out ->
                for (entry in input.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    if (entry.name == "chapters.json") out.write("[]".toByteArray())
                    else input.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
        assertTrue(runCatching { ComicPublishExporter.importEditableProjectBundle(broken, "missing", target) }.isFailure)
        assertNull(target.loadProductionSettings("missing"))
    }

    @Test fun legacyBundleWithoutIndexInvalidatesDerivedExportsAfterImport() = runTest {
        val sourceRoot = temp.newFolder("legacy_source")
        val source = ComicBookStore(sourceRoot)
        val base = chapter(source, "legacy")
        val pipeline = ComicGenerationPipeline(
            comicStore = source,
            panelImageGenerator = { _, _, _, _ -> error("Unexpected image request") }
        )
        val exported = pipeline.composeAndExportChapter("project", base.id, exportCbz = true)
        assertNotNull(exported.exportedVersion)
        assertTrue(exported.exportedCbzPath.isNotBlank())
        assertTrue(exported.pages.all { it.renderedPagePath.isNotBlank() })

        val complete = ComicPublishExporter.exportEditableProjectBundle(
            "project", source, File(temp.root, "legacy-complete.hgcomic.zip")
        )
        val index = ZipFile(complete).use { zip ->
            val text = zip.getInputStream(zip.getEntry("bundle_index.json")).bufferedReader().readText()
            Json { ignoreUnknownKeys = true }.decodeFromString(ComicEditableBundleIndex.serializer(), text)
        }
        val panelImages = exported.panels.map { it.imagePath }.toSet()
        val keep = index.files.filter { it.originalPath in panelImages }.map { it.entryName }.toSet() + "chapters.json"
        assertTrue(keep.size >= exported.panels.size + 1)
        val legacy = File(temp.root, "legacy-no-index.hgcomic.zip")
        ZipFile(complete).use { input ->
            ZipOutputStream(legacy.outputStream()).use { out ->
                for (name in keep) {
                    val entry = checkNotNull(input.getEntry(name))
                    out.putNextEntry(ZipEntry(name))
                    input.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
        assertNull(ComicPublishManifest.readManifest(legacy))

        val targetRoot = temp.newFolder("legacy_target")
        val target = ComicBookStore(targetRoot)
        assertEquals(1, ComicPublishExporter.importEditableProjectBundle(legacy, "project", target))
        val imported = target.listChapters("project").single()
        assertNull(imported.exportedVersion)
        assertEquals("", imported.exportOptionsKey)
        assertEquals("", imported.exportedCbzPath)
        assertEquals("", imported.exportedCoverPath)
        assertTrue(imported.exportedStripPaths.isEmpty())
        assertTrue(imported.pages.all { it.renderedPagePath.isEmpty() })
        assertTrue(imported.exportPaths().isEmpty())
        assertEquals(exported.contentVersion, imported.contentVersion)
        assertTrue(imported.panels.all { it.status == ComicPanelStatus.READY })
        for (panel in imported.panels) {
            val image = File(panel.imagePath)
            assertTrue(panel.imagePath.isNotBlank())
            assertTrue(image.toPath().startsWith(targetRoot.toPath()))
            assertTrue(ComicExporter.isDecodableImage(image))
        }
    }

    @Test fun exportsNumberChaptersSequentiallyWithoutSubchapterOrIdentifierCollisions() {
        val store = ComicBookStore(temp.root)
        val subFirst = store.saveChapter(chapter(store, "sub1").copy(
            parentChapterNumber = 1, subEpisodeIndex = 1, subEpisodeTotal = 2
        ))
        val subSecond = store.saveChapter(chapter(store, "sub2").copy(
            parentChapterNumber = 1, subEpisodeIndex = 2, subEpisodeTotal = 2
        ))
        val real101 = chapter(store, "real101", 101)
        val input = listOf(real101, subSecond, subFirst)
        val dir = File(temp.root, "numbered_exports").apply { mkdirs() }
        val renderer = ComicPageRenderer()
        val config = ComicBookPublishConfig(exportWidthPx = 480)
        val raw = ComicPublishExporter.exportUnletteredZip(input, renderer, File(dir, "raw.zip"), config)
        val layered = ComicPublishExporter.exportLayeredZip(input, renderer, File(dir, "layers.zip"), config)
        val flat = ComicPublishExporter.exportPlatformRenamedPanelsZip(input, renderer, File(dir, "flat.zip"), config)
        val bundle = ComicPublishExporter.exportEditableProjectBundle("project", store, File(dir, "book.hgcomic.zip"))
        val expectedOrder = listOf("sub1", "sub2", "real101")
        for (file in listOf(raw, layered, flat, bundle)) {
            val manifest = checkNotNull(ComicPublishManifest.readManifest(file))
            assertEquals(expectedOrder, manifest.sourceChapterIds)
            assertTrue(manifest.entries.isNotEmpty())
            assertEquals(manifest.entries.size, manifest.entries.map { it.name }.distinct().size)
            assertTrue(ComicPublishManifest.verifyZipEntryContents(file, manifest.entries))
        }
        ZipFile(raw).use { zip ->
            assertEquals(9, zip.size())
            val names = zip.entries().toList().map { it.name }
            assertTrue(names.contains("raw_ch001_p001.png"))
            assertTrue(names.contains("raw_ch002_p001.png"))
            assertTrue(names.contains("raw_ch003_p001.png"))
        }
        ZipFile(layered).use { zip ->
            assertEquals(14, zip.size())
            val names = zip.entries().toList().map { it.name }
            assertTrue(names.contains("raw_panels/raw_ch001_p001.png"))
            assertTrue(names.contains("raw_panels/raw_ch003_p001.png"))
            assertTrue(names.any { it.startsWith("pages/ch001_") })
            assertTrue(names.any { it.startsWith("pages/ch002_") })
            assertTrue(names.any { it.startsWith("pages/ch003_") })
        }
        ZipFile(flat).use { zip ->
            assertEquals(3, zip.size())
            val names = zip.entries().toList().map { it.name }.sorted()
            assertEquals(listOf("ch001_p001.png", "ch002_p001.png", "ch003_p001.png"), names)
        }
        ZipFile(bundle).use { zip ->
            val chaptersJson = zip.getInputStream(zip.getEntry("chapters.json")).bufferedReader().readText()
            val saved = Json { ignoreUnknownKeys = true }
                .decodeFromString(ListSerializer(ComicChapter.serializer()), chaptersJson)
            assertEquals(listOf("sub1", "sub2", "real101"), saved.map { it.id })
            val indexJson = zip.getInputStream(zip.getEntry("bundle_index.json")).bufferedReader().readText()
            val index = Json { ignoreUnknownKeys = true }
                .decodeFromString(ComicEditableBundleIndex.serializer(), indexJson)
            assertEquals(9, index.files.size)
        }
    }
}
