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
            cameraMovement = "DOLLY_IN",
            dialogue = "别回头。",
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
    fun resolveTakeFileStatusOnIoClassifiesPathsWithoutMainThreadDiskIo() = runBlocking {
        val existingFile = tempFolder.newFile("take_01.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val missingPath = File(tempFolder.root, "missing_take.mp4").absolutePath

        assertEquals("路径为空", resolveTakeFileStatusOnIo("   "))
        assertEquals("云端视频", resolveTakeFileStatusOnIo("https://cdn.example.com/take.mp4"))
        assertEquals("云端视频", resolveTakeFileStatusOnIo("http://cdn.example.com/take.mp4"))
        assertEquals("本地就绪", resolveTakeFileStatusOnIo(existingFile.absolutePath))
        assertEquals("本地文件缺失", resolveTakeFileStatusOnIo(missingPath))
        assertEquals("本地文件缺失", resolveTakeFileStatusOnIo(tempFolder.root.absolutePath))
    }

    @Test
    fun computeDownscaledDimensionsPrevents4kOomAndPreservesAspectRatio() {
        assertEquals(480 to 270, computeDownscaledDimensions(3840, 2160, 480))
        assertEquals(270 to 480, computeDownscaledDimensions(2160, 3840, 480))
        assertEquals(320 to 240, computeDownscaledDimensions(320, 240, 480))
        assertEquals(0 to 0, computeDownscaledDimensions(0, 0, 480))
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

    @Test
    fun resolveExistingOutputFileOnIoReturnsOnlyExistingFiles() = runBlocking {
        val exportFile = tempFolder.newFile("episode_01.fcpxml").apply { writeText("<fcpxml/>") }
        val missing = File(tempFolder.root, "missing.fcpxml")

        assertEquals(exportFile, resolveExistingOutputFileOnIo(exportFile.absolutePath))
        assertNull(resolveExistingOutputFileOnIo(missing.absolutePath))
        assertNull(resolveExistingOutputFileOnIo(tempFolder.root.absolutePath))
        assertNull(resolveExistingOutputFileOnIo("   "))
    }

    @Test
    fun sampleWaveformAmplitudesIsNullSafeAndHandlesEmptyOrValidArrays() {
        assertNull(sampleWaveformAmplitudes(null, 12))
        assertNull(sampleWaveformAmplitudes(FloatArray(0), 12))

        val source = floatArrayOf(0.1f, 0.5f, 0.9f, 0.3f)
        val sampled = sampleWaveformAmplitudes(source, 8)
        assertNotNull(sampled)
        assertEquals(8, sampled!!.size)

        val zeroBars = sampleWaveformAmplitudes(source, 0)
        assertNotNull(zeroBars)
        assertEquals(0, zeroBars!!.size)
    }
}
