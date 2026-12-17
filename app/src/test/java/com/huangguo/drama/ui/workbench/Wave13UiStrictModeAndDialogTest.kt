package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.remote.ShotRewritePreset
import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.ui.components.resolveValidCoverModelOnIo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Wave13UiStrictModeAndDialogTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun executeShotRewriteProposalSuccessUpdatesProposalAndClearsLoading() = runBlocking {
        val loadingStates = mutableListOf<Boolean>()
        var capturedProposal: ShotRewriteProposal? = null
        var capturedError: String? = "stale error"
        var trimmedArg = ""
        val expected = ShotRewriteProposal(
            visualPrompt = "雨夜逆光特写",
            dialogue = "别回头。",
            cameraMovement = "STATIC",
            rationale = "增强悬疑张力"
        )

        executeShotRewriteProposal(
            preset = ShotRewritePreset.CINEMATIC_CAMERA,
            customInstruction = "  压低机位  ",
            onGenerateProposal = { _, instruction ->
                trimmedArg = instruction
                Result.success(expected)
            },
            onLoadingChange = { loadingStates += it },
            onProposal = { capturedProposal = it },
            onError = { capturedError = it }
        )

        assertEquals("压低机位", trimmedArg)
        assertEquals(expected, capturedProposal)
        assertNull(capturedError)
        assertEquals(listOf(true, false), loadingStates)
    }

    @Test
    fun executeShotRewriteProposalUnexpectedExceptionRecoversLoadingAndShowsError() = runBlocking {
        val loadingStates = mutableListOf<Boolean>()
        var capturedProposal: ShotRewriteProposal? = null
        var capturedError: String? = null

        executeShotRewriteProposal(
            preset = ShotRewritePreset.TIGHTEN_DIALOGUE,
            customInstruction = "",
            onGenerateProposal = { _, _ -> throw IllegalStateException("网络超时 504") },
            onLoadingChange = { loadingStates += it },
            onProposal = { capturedProposal = it },
            onError = { capturedError = it }
        )

        assertNull(capturedProposal)
        assertEquals("网络超时 504", capturedError)
        assertEquals(listOf(true, false), loadingStates)

        // Fallback message when exception has null message
        var fallbackError: String? = null
        var finalLoading = true
        executeShotRewriteProposal(
            preset = ShotRewritePreset.CUSTOM,
            customInstruction = "改写",
            onGenerateProposal = { _, _ -> throw RuntimeException() },
            onLoadingChange = { finalLoading = it },
            onProposal = {},
            onError = { fallbackError = it }
        )
        assertFalse(finalLoading)
        assertEquals(DEFAULT_REWRITE_ERROR_MESSAGE, fallbackError)
    }

    @Test
    fun executeShotRewriteProposalRethrowsCancellationAndResetsLoading() = runBlocking {
        val loadingStates = mutableListOf<Boolean>()
        var capturedError: String? = null
        var cancelled = false

        try {
            executeShotRewriteProposal(
                preset = ShotRewritePreset.EMOTIONAL_CLOSEUP,
                customInstruction = "",
                onGenerateProposal = { _, _ -> throw CancellationException("dialog closed") },
                onLoadingChange = { loadingStates += it },
                onProposal = {},
                onError = { capturedError = it }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }

        assertTrue(cancelled)
        assertNull(capturedError)
        assertEquals(listOf(true, false), loadingStates)
    }

    @Test
    fun resolveValidCoverModelOnIoHandlesLocalAndRemoteUris() = runBlocking {
        val nonEmptyCover = tempFolder.newFile("cover.jpg").apply { writeBytes(byteArrayOf(9, 8, 7)) }
        val emptyCover = tempFolder.newFile("empty_cover.jpg")
        val missingCover = File(tempFolder.root, "missing_cover.jpg")

        assertEquals(nonEmptyCover, resolveValidCoverModelOnIo(nonEmptyCover.absolutePath))
        assertNull(resolveValidCoverModelOnIo(emptyCover.absolutePath))
        assertNull(resolveValidCoverModelOnIo(missingCover.absolutePath))
        assertEquals(
            "https://cdn.example.com/poster.png",
            resolveValidCoverModelOnIo("https://cdn.example.com/poster.png")
        )
        assertNull(resolveValidCoverModelOnIo("   "))
    }

    @Test
    fun resolveTurnaroundImageModelPrioritizesExplicitThenLocalSheetThenReferenceUrl() = runBlocking {
        val filesDir = tempFolder.newFolder("files")
        val turnaroundDir = File(filesDir, "character_turnarounds").apply { mkdirs() }
        val sheetFile = File(turnaroundDir, "char_01.png").apply { writeBytes(byteArrayOf(1, 2)) }
        val explicitFile = tempFolder.newFile("explicit_turnaround.png").apply { writeBytes(byteArrayOf(3, 4)) }
        val character = CharacterAsset(
            id = "char_01",
            projectId = "proj_1",
            name = "林墨",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，黑发短碎",
            wardrobePrompt = "黑色风衣",
            referenceImageUrl = "https://cdn.example.com/linmo.png"
        )

        // 1. Explicit existing path wins
        assertEquals(
            explicitFile,
            resolveTurnaroundImageModel(filesDir, character, explicitFile.absolutePath)
        )
        // 2. Local character_turnarounds sheet wins when explicit path missing
        assertEquals(
            sheetFile,
            resolveTurnaroundImageModel(filesDir, character, File(filesDir, "nope.png").absolutePath)
        )
        // 3. Falls back to referenceImageUrl when no local file exists
        val otherChar = character.copy(id = "char_99")
        assertEquals(
            "https://cdn.example.com/linmo.png",
            resolveTurnaroundImageModel(filesDir, otherChar, null)
        )
    }
}
