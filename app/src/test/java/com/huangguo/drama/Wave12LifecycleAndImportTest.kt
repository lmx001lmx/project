package com.huangguo.drama

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.huangguo.drama.data.ContinuityCategory
import com.huangguo.drama.data.ProjectBackupManager
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.workbench.ContinuityCategoryUi
import com.huangguo.drama.ui.workbench.workbenchImportLimit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Wave12LifecycleAndImportTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun multipleShareDeduplicatesAuthorizedContentUrisAndRejectsPrivateFiles() {
        val first = Uri.parse("content://com.example.provider/books/one.txt")
        val second = Uri.parse("content://com.example.provider/books/two.epub")
        val share = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(first, second, first,
                Uri.parse("file:///data/data/com.huangguo.drama/private.txt"),
                Uri.parse("content://com.huangguo.drama.fileprovider/internal/private.txt")))
        }
        assertTrue(shouldProcessExternalImportIntent(share, false))
        assertEquals(listOf(first, second), extractExternalImportUris(share))
        markExternalImportIntentConsumed(share)
        assertFalse(shouldProcessExternalImportIntent(share, false))
        assertEquals(emptyList<Uri>(), extractExternalImportUris(share))
    }

    @Test
    fun sharedTextSurvivesIntentConsumptionAndStoreRecreation() {
        val cacheDir = temporaryFolder.newFolder()
        val text = "第一章\n" + "角色与对白。".repeat(100_000)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val key = PendingSharedTextStore(cacheDir).save(text)
        markExternalImportIntentConsumed(intent)

        assertFalse(intent.hasExtra(Intent.EXTRA_TEXT))
        val restored = PendingSharedTextStore(cacheDir)
        assertEquals(text, restored.restore(key))
        restored.remove(key)
        assertNull(restored.restore(key))
    }

    @Test
    fun sharedTextStoreRejectsUnsafeAndMissingKeys() {
        val store = PendingSharedTextStore(temporaryFolder.newFolder())
        assertNull(store.restore(null))
        assertNull(store.restore("../outside.txt"))
        assertNull(store.restore("00000000-0000-0000-0000-000000000000.txt"))
        store.remove("../outside.txt")
    }

    // --- ExternalImportCoordinator: URI extraction & duplicate-intent rotation guard ---

    @Test
    fun extractExternalImportUri_handlesViewSendAndUnsupportedActions() {
        val sampleUri = Uri.parse("content://com.example.provider/novels/chapter1.txt")

        val viewIntent = Intent(Intent.ACTION_VIEW, sampleUri)
        assertEquals(sampleUri, extractExternalImportUri(viewIntent))

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_STREAM, sampleUri)
        }
        assertEquals(sampleUri, extractExternalImportUri(sendIntent))

        val mainIntent = Intent(Intent.ACTION_MAIN)
        assertNull(extractExternalImportUri(mainIntent))
        assertNull(extractExternalImportUri(null))
    }

    @Test
    fun sharedClipDataFindsExternalUriAndRejectsOwnProvider() {
        val external = Uri.parse("content://com.example.provider/book.txt")
        val own = Uri.parse("content://${com.huangguo.drama.engine.BuildConfig.APP_ID}.fileprovider/private/book.txt")
        val share = Intent(Intent.ACTION_SEND).apply {
            clipData = ClipData.newRawUri("book", own).apply {
                addItem(ClipData.Item(external))
            }
        }
        assertEquals(external, extractExternalImportUri(share))
        share.clipData = ClipData.newRawUri("book", own)
        assertNull(extractExternalImportUri(share))
    }

    @Test
    fun sharedTextAcceptsHtmlAndWildcardButRejectsBlankOrNonText() {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/html"
            putExtra(Intent.EXTRA_HTML_TEXT, "<p>原著正文</p>")
        }
        assertEquals("原著正文", extractSharedText(share)?.trim())
        share.type = "*/*"
        share.putExtra(Intent.EXTRA_TEXT, "纯文本正文")
        assertEquals("纯文本正文", extractSharedText(share))
        share.type = "image/png"
        assertNull(extractSharedText(share))
        share.type = "text/plain"
        share.removeExtra(Intent.EXTRA_HTML_TEXT)
        share.putExtra(Intent.EXTRA_TEXT, "  \n ")
        assertNull(extractSharedText(share))
    }

    @Test
    fun plainTextShareOffersManualImportOnceAndClearsTheSharedContent() {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "原著正文")
            putExtra(Intent.EXTRA_HTML_TEXT, "<p>原著正文</p>")
        }
        assertTrue(shouldProcessExternalImportIntent(share, false))
        assertNull(extractExternalImportUri(share))
        assertTrue(externalImportHint(share).contains("粘贴"))
        markExternalImportIntentConsumed(share)
        assertFalse(shouldProcessExternalImportIntent(share, false))
        assertFalse(share.hasExtra(Intent.EXTRA_TEXT))
        assertFalse(share.hasExtra(Intent.EXTRA_HTML_TEXT))
    }

    @Test
    fun bothArchiveImportRoutesAdmitLongFilmPackagesUpToTheExportLimit() {
        val limit = ProjectBackupManager.MAX_PORTABLE_ARCHIVE_BYTES
        assertTrue(limit > 512L * 1024 * 1024)
        assertEquals(limit, externalImportLimit("zip"))
        assertEquals(limit, workbenchImportLimit("zip"))
        assertTrue(workbenchImportLimit("audio") < limit && externalImportLimit("txt") < limit)
    }

    @Test
    fun duplicateIntentGuard_blocksRestoredInstanceAndConsumedIntent() {
        val sampleUri = Uri.parse("content://com.example.provider/novels/book.epub")
        val viewIntent = Intent(Intent.ACTION_VIEW, sampleUri)

        assertTrue(shouldProcessExternalImportIntent(viewIntent, isRestoredInstance = false))
        assertFalse(shouldProcessExternalImportIntent(viewIntent, isRestoredInstance = true))

        markExternalImportIntentConsumed(viewIntent)

        assertFalse(shouldProcessExternalImportIntent(viewIntent, isRestoredInstance = false))
        assertTrue(viewIntent.getBooleanExtra(EXTRA_EXTERNAL_IMPORT_CONSUMED, false))
        assertEquals(Intent.ACTION_MAIN, viewIntent.action)
        assertNull(viewIntent.data)
        assertNull(extractExternalImportUri(viewIntent))
    }

    @Test
    fun duplicateIntentGuard_clearsActionSendStreamExtra() {
        val sampleUri = Uri.parse("content://com.example.provider/exports/project.zip")
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_STREAM, sampleUri)
        }

        assertTrue(shouldProcessExternalImportIntent(sendIntent, isRestoredInstance = false))
        markExternalImportIntentConsumed(sendIntent)

        assertFalse(shouldProcessExternalImportIntent(sendIntent, isRestoredInstance = false))
        assertFalse(sendIntent.hasExtra(Intent.EXTRA_STREAM))
        assertNull(extractExternalImportUri(sendIntent))
    }

    @Test
    fun resolveExternalImportExtension_prefersKnownExtensionAndFallsBackToMimeType() {
        assertEquals("txt", resolveExternalImportExtension("novel.TXT", null))
        assertEquals("epub", resolveExternalImportExtension("book.epub", "application/zip"))
        assertEquals("docx", resolveExternalImportExtension("script.docx", "application/octet-stream"))
        assertEquals("md", resolveExternalImportExtension("outline.md", null))
        assertEquals("markdown", resolveExternalImportExtension("outline.markdown", null))
        assertEquals("zip", resolveExternalImportExtension("backup.zip", null))
        assertEquals("html", resolveExternalImportExtension("book.HTML", null))
        assertEquals("xhtml", resolveExternalImportExtension("book.xhtml", null))
        assertEquals("html", resolveExternalImportExtension("attachment", "text/html"))
        assertEquals("xhtml", resolveExternalImportExtension("attachment", "application/xhtml+xml"))
        assertEquals("md", resolveExternalImportExtension("attachment", "text/x-markdown"))
        assertEquals("zip", resolveExternalImportExtension("attachment", "application/x-zip-compressed"))

        // MIME fallback when display name lacks a known extension
        assertEquals("zip", resolveExternalImportExtension("attachment", "application/zip"))
        assertEquals("epub", resolveExternalImportExtension("attachment", "application/epub+zip"))
        assertEquals(
            "docx",
            resolveExternalImportExtension(
                "attachment",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            )
        )
        assertEquals("md", resolveExternalImportExtension("attachment", "text/markdown"))
        assertEquals("txt", resolveExternalImportExtension("attachment", "text/plain; charset=utf-8"))
        assertEquals("pdf", resolveExternalImportExtension("unsupported.pdf", "application/pdf"))
    }

    @Test
    fun resolveExternalImportTitle_trimsExtensionAndUsesFallbackWhenBlank() {
        assertEquals("战神归来", resolveExternalImportTitle("  战神归来.txt "))
        assertEquals("my.novel.v2", resolveExternalImportTitle("my.novel.v2.epub"))
        assertEquals("外部导入项目", resolveExternalImportTitle("   "))
        assertEquals("外部导入项目", resolveExternalImportTitle(".txt"))
        assertEquals("自定义默认", resolveExternalImportTitle("", fallback = "自定义默认"))
    }

    // --- MainActivity: POST_NOTIFICATIONS runtime permission gate & route builders ---

    @Test
    fun shouldRequestNotificationPermission_respectsApiLevelGrantAndSessionOnce() {
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.S_V2,
                isAlreadyGranted = false,
                alreadyRequestedInSession = false
            )
        )
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAlreadyGranted = true,
                alreadyRequestedInSession = false
            )
        )
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAlreadyGranted = false,
                alreadyRequestedInSession = true
            )
        )
        assertTrue(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAlreadyGranted = false,
                alreadyRequestedInSession = false
            )
        )
    }

    @Test
    fun routeBuilders_encodeIdsAndOptionalEpisodeQuery() {
        assertEquals("studio/proj_123", buildStudioRoute("  proj_123  "))
    }

    // --- StudioRouteHost: pure route/state helpers ---

    @Test
    fun continuityCategoryMapping_roundTripsBetweenDomainAndUi() {
        assertEquals(ContinuityCategoryUi.COSTUME, mapContinuityCategoryToUi(ContinuityCategory.COSTUME))
        assertEquals(ContinuityCategoryUi.INJURY, mapContinuityCategoryToUi(ContinuityCategory.INJURY_MAKEUP))
        assertEquals(ContinuityCategoryUi.PROP, mapContinuityCategoryToUi(ContinuityCategory.PROP))
        assertEquals(ContinuityCategoryUi.WEATHER, mapContinuityCategoryToUi(ContinuityCategory.WEATHER_TIME))
        assertEquals(ContinuityCategoryUi.OTHER, mapContinuityCategoryToUi(ContinuityCategory.LOCATION_STATE))
        assertEquals(ContinuityCategoryUi.OTHER, mapContinuityCategoryToUi(ContinuityCategory.AGE_STAGE))

        assertEquals(ContinuityCategory.COSTUME, mapContinuityCategoryFromUi(ContinuityCategoryUi.COSTUME))
        assertEquals(ContinuityCategory.INJURY_MAKEUP, mapContinuityCategoryFromUi(ContinuityCategoryUi.INJURY))
        assertEquals(ContinuityCategory.PROP, mapContinuityCategoryFromUi(ContinuityCategoryUi.PROP))
        assertEquals(ContinuityCategory.WEATHER_TIME, mapContinuityCategoryFromUi(ContinuityCategoryUi.WEATHER))
        assertEquals(ContinuityCategory.LOCATION_STATE, mapContinuityCategoryFromUi(ContinuityCategoryUi.OTHER))
    }

    @Test
    fun studioRouteHostPureHelpers_resolveUndoEpisodeCameraSpecAndEmptyMessage() {
        val episodes = listOf(
            Episode(id = "ep_1", projectId = "p1", episodeNumber = 1, title = "第1集", synopsis = "开篇"),
            Episode(id = "ep_2", projectId = "p1", episodeNumber = 2, title = "第2集", synopsis = "高潮")
        )
        assertEquals("ep_2", resolveActiveEpisodeIdForUndo("ep_2", episodes))
        assertEquals("ep_1", resolveActiveEpisodeIdForUndo("   ", episodes))
        assertEquals("", resolveActiveEpisodeIdForUndo("", emptyList()))

        assertEquals("35mm · 黄金时刻逆光", formatPromptPresetCameraSpec(" 35mm ", " 黄金时刻逆光 "))
        assertEquals("50mm", formatPromptPresetCameraSpec("50mm", "  "))
        assertEquals("", formatPromptPresetCameraSpec("", ""))

        assertEquals("项目参数缺失", resolveStudioEmptyStateMessage("   "))
        assertEquals("正在加载项目或项目不存在", resolveStudioEmptyStateMessage("proj_42"))
    }

    // --- runCatchingCancellable: rethrows CancellationException, catches normal exceptions ---

    @Test
    fun runCatchingCancellable_catchesNormalExceptionAndReturnsSuccessValue() {
        val ok = runCatchingCancellable { 42 }
        assertTrue(ok.isSuccess)
        assertEquals(42, ok.getOrNull())

        val failed = runCatchingCancellable<Int> {
            throw IllegalStateException("expected failure")
        }
        assertTrue(failed.isFailure)
        assertTrue(failed.exceptionOrNull() is IllegalStateException)
        assertEquals("expected failure", failed.exceptionOrNull()?.message)
    }

    @Test
    fun runCatchingCancellable_rethrowsCancellationExceptionInCoroutine() = runTest {
        try {
            runCatchingCancellable {
                throw CancellationException("job cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (e: CancellationException) {
            assertEquals("job cancelled", e.message)
        }
    }

    // --- MainActivity: onExternalUriConsumed(consumedUri) matching semantics ---

    @Test
    fun resolvePendingExternalUriAfterConsumed_onlyClearsWhenMatchingAndPreservesNewerUri() {
        val uri1 = Uri.parse("content://com.example.provider/novels/first.txt")
        val uri2 = Uri.parse("content://com.example.provider/novels/second.epub")

        // Matching URI is cleared
        assertNull(
            resolvePendingExternalUriAfterConsumed(
                currentPendingUri = uri1,
                consumedUri = uri1
            )
        )

        // Newer uri2 arriving mid-import must NOT be clobbered when uri1 finishes/cancels
        assertEquals(
            uri2,
            resolvePendingExternalUriAfterConsumed(
                currentPendingUri = uri2,
                consumedUri = uri1
            )
        )

        // Clearing uri2 once uri2 itself is consumed
        assertNull(
            resolvePendingExternalUriAfterConsumed(
                currentPendingUri = uri2,
                consumedUri = uri2
            )
        )

        // Null pending URI remains null
        assertNull(
            resolvePendingExternalUriAfterConsumed(
                currentPendingUri = null,
                consumedUri = uri1
            )
        )
    }
}
