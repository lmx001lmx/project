package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.FilmPlan
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.data.FilmShotPlan
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.EpisodeAudioMixPipeline
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class Wave7TimelineAndUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleShot(
        id: String,
        index: Int,
        durationSeconds: Int = 5,
        audioOffsetMs: Long = 0L,
        lipSyncedVideoPath: String = ""
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_wave7",
        projectId = "proj_wave7",
        shotIndex = index,
        visualPrompt = "测试分镜画面#$index",
        dialogue = "测试对白#$index",
        durationSeconds = durationSeconds,
        status = ShotStatus.COMPLETED,
        audioOffsetMs = audioOffsetMs,
        lipSyncedVideoPath = lipSyncedVideoPath
    )

    @Test
    fun timelinePlayheadMappingRoundTripsAndRulerTapSeeksToMs() {
        val durations = listOf(4_000L, 6_000L, 5_000L)
        val widths = durations.map { shotBlockWidth(it, zoomScale = 1.0f).value }

        val midShot2Dp = mapTimelinePositionMsToDp(7_000L, durations, widths)
        val roundTrippedMs = mapTimelineDpToPositionMs(midShot2Dp, durations, widths)
        assertTrue("Expected ~7000ms, got $roundTrippedMs", abs(roundTrippedMs - 7_000L) <= 25L)

        assertEquals(0L, mapTimelineDpToPositionMs(-10f, durations, widths))
        assertEquals(15_000L, mapTimelineDpToPositionMs(9999f, durations, widths))

        val shots = listOf(
            sampleShot("s1", 1, durationSeconds = 4),
            sampleShot("s2", 2, durationSeconds = 6),
            sampleShot("s3", 3, durationSeconds = 5)
        )
        var currentPosMs by mutableLongStateOf(2_000L)
        val seekCalls = mutableListOf<Long>()

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = "s1",
                    hasBgm = false,
                    onSelectShot = {},
                    onUpdateTrimAndOffset = { _, _, _, _ -> },
                    onMoveShot = { _, _ -> },
                    currentPositionMs = currentPosMs,
                    onSeekToMs = { targetMs ->
                        seekCalls += targetMs
                        currentPosMs = targetMs
                    }
                )
            }
        }

        composeRule.onNodeWithTag(TIMELINE_TIME_RULER_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(TIMELINE_PLAYHEAD_HANDLE_TAG).assertIsDisplayed()

        composeRule.onNodeWithTag(TIMELINE_TIME_RULER_TAG).performTouchInput {
            click(center)
        }
        composeRule.waitForIdle()

        assertTrue("Tapping ruler should invoke onSeekToMs", seekCalls.isNotEmpty())
        val tappedMs = seekCalls.last()
        assertTrue("Tapped ms ($tappedMs) should be within (0, 15000]", tappedMs in 1L..15_000L)
    }

    @Test
    fun rulerSeeksIntoTheRenderedShotAfterTheIntro() {
        val rendered = FilmShotPlan("looped", 1L, 2_000L, 0L, 2_000L,
            listOf(0L to 2_000L, 0L to 2_000L), 4_000L, 3_000L)
        val playback = FilmPlayback("ep_wave7", 1L, FilmPlan("movie", 1, 1,
            listOf(rendered), "intro" to 3_000L, null))
        val seeks = mutableListOf<Long>()
        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = listOf(sampleShot("looped", 1, durationSeconds = 2)),
                    selectedShotId = "looped", hasBgm = false, onSelectShot = {},
                    onUpdateTrimAndOffset = { _, _, _, _ -> }, onMoveShot = { _, _ -> },
                    film = playback, onSeekToMs = { seeks += it }
                )
            }
        }
        composeRule.onNodeWithTag(TIMELINE_TIME_RULER_TAG).performTouchInput { click(center) }
        composeRule.waitForIdle()
        assertTrue("Expected middle of rendered shot, got $seeks", abs(seeks.last() - 5_000L) <= 50L)
    }

    @Test
    fun lipSyncedShotLocksAudioOffsetButtonsAndDisplaysHint() {
        var shots by mutableStateOf(
            listOf(
                sampleShot(
                    id = "shot_lip",
                    index = 1,
                    durationSeconds = 5,
                    audioOffsetMs = 0L,
                    lipSyncedVideoPath = "/tmp/fake_lipsync_shot_1.mp4"
                )
            )
        )
        val offsetUpdates = mutableListOf<Long>()

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = "shot_lip",
                    hasBgm = false,
                    onSelectShot = {},
                    onUpdateTrimAndOffset = { _, _, _, audioOffset ->
                        offsetUpdates += audioOffset
                    },
                    onMoveShot = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithTag(TIMELINE_LIPSYNC_LOCK_BADGE_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("口型已锁 0ms").assertIsDisplayed()
        composeRule.onNodeWithText("音画-0.2s").assertIsNotEnabled()
        composeRule.onNodeWithText("音画+0.2s").assertIsNotEnabled()
        assertTrue(offsetUpdates.isEmpty())

        // 清除口型视频路径后应恢复音画微调按钮并隐藏锁定提示
        shots = listOf(
            sampleShot(
                id = "shot_lip",
                index = 1,
                durationSeconds = 5,
                audioOffsetMs = 0L,
                lipSyncedVideoPath = ""
            )
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(TIMELINE_LIPSYNC_LOCK_BADGE_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("音画-0.2s").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(-200L), offsetUpdates)
    }

    @Test
    fun previewPlayerHandlesSeekRequestReportsPositionAndPassesTimestampInReviewNote() {
        // Give Media3 a real, seekable timeline without depending on a device video codec.
        val media = tempFolder.newFile("wave7_preview.wav").apply {
            EpisodeAudioMixPipeline.writeSilenceWav(this, 8_000L)
        }
        val shot = FilmShotPlan("shot_sync_1", 1L, 5_000L, 0L, 5_000L,
            listOf(0L to 5_000L), 5_000L, 3_000L)
        val playback = FilmPlayback("ep_wave7", 1L, FilmPlan(media.absolutePath, media.length(), media.lastModified(),
            listOf(shot), "intro.mp4" to 3_000L, null))
        var seekReq by mutableStateOf<Pair<Long, Long>?>(null)
        val reportedPositions = mutableListOf<Long>()
        val capturedNotes = mutableListOf<Triple<String, ReviewIssueTag, Long>>()

        composeRule.setContent {
            HuangguoTheme {
                InlineCinemaPreviewPlayer(
                    videoPath = media.absolutePath,
                    film = playback,
                    aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                    title = "Wave7 双向同步测试",
                    currentShotId = "stale_selection",
                    seekRequest = seekReq,
                    onPositionChanged = { reportedPositions += it },
                    onAddQuickReviewNoteWithTimestamp = { shotId, tag, _, timestampMs ->
                        capturedNotes += Triple(shotId, tag, timestampMs)
                    }
                )
            }
        }

        composeRule.waitForIdle()

        // 片头没有镜头归属，不能使用之前选中的镜头写入批注。
        seekReq = 1_000L to 1L
        composeRule.waitUntil(5_000L) { 1_000L in reportedPositions }
        composeRule.onNodeWithText("记批注").assertDoesNotExist()

        // 外部下发 seekRequest -> 播放器更新当前位置并回调 onPositionChanged
        seekReq = 3_500L to 2L
        composeRule.waitForIdle()
        assertTrue("Expected 3500L in $reportedPositions", 3_500L in reportedPositions)

        // 打开快捷批注并保存 -> 透传当前 timestampMs
        composeRule.onNodeWithText("记批注").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("保存批注").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, capturedNotes.size)
        assertEquals("shot_sync_1", capturedNotes.first().first)
        assertEquals(3_500L, capturedNotes.first().third)

        // 校验多镜预演全局毫秒到分段偏移映射
        assertEquals(0 to 2_500L, resolvePlaylistSeekTarget(listOf(4_000L, 6_000L), 2_500L))
        assertEquals(1 to 1_500L, resolvePlaylistSeekTarget(listOf(4_000L, 6_000L), 5_500L))
    }

    @Test
    fun continuityPanelSupportsEndEpisodeInputAndActiveToggle() {
        var states by mutableStateOf(
            listOf(
                ContinuityStateUiItem(
                    id = "c_active_1",
                    category = ContinuityCategoryUi.COSTUME,
                    subject = "林渊",
                    description = "玄色暗纹长袍",
                    startEpisodeIndex = 1,
                    endEpisodeIndex = 4,
                    isActive = true
                )
            )
        )
        val addedWithEnd = mutableListOf<Pair<String, Int?>>()
        val toggleCalls = mutableListOf<Pair<String, Boolean>>()

        composeRule.setContent {
            HuangguoTheme {
                ContinuityTrackerPanel(
                    currentEpisodeIndex = 3,
                    activeStates = states,
                    onAddState = { _, _, _ -> },
                    onDeleteState = {},
                    onAutoExtractFromChapter = {},
                    onAddStateWithEndEpisode = { cat, subject, desc, endEp ->
                        addedWithEnd += subject to endEp
                        states = states + ContinuityStateUiItem(
                            id = "c_added_${addedWithEnd.size}",
                            category = cat,
                            subject = subject,
                            description = desc,
                            startEpisodeIndex = 3,
                            endEpisodeIndex = endEp,
                            isActive = true
                        )
                    },
                    onToggleStateActive = { stateId, nextActive ->
                        toggleCalls += stateId to nextActive
                        states = states.map {
                            if (it.id == stateId) it.copy(isActive = nextActive) else it
                        }
                    }
                )
            }
        }

        // 初始 1 项生效，点击「停用」切换为已停用
        composeRule.onNodeWithText("1 项生效", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_TOGGLE_ACTIVE_PREFIX}c_active_1")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("c_active_1" to false), toggleCalls)
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_INACTIVE_BADGE_PREFIX}c_active_1").assertIsDisplayed()
        composeRule.onNodeWithText("已停用").assertIsDisplayed()
        composeRule.onNodeWithText("重新启用").assertIsDisplayed()
        composeRule.onNodeWithText("0 项生效", useUnmergedTree = true).assertIsDisplayed()

        // 点击「重新启用」恢复激活
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_TOGGLE_ACTIVE_PREFIX}c_active_1").performClick()
        composeRule.waitForIdle()
        assertEquals("c_active_1" to true, toggleCalls.last())
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_INACTIVE_BADGE_PREFIX}c_active_1").assertDoesNotExist()
        composeRule.onNodeWithText("1 项生效", useUnmergedTree = true).assertIsDisplayed()

        // 展开新增表单，输入结束集数 6 并保存
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_TOGGLE_ADD_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_INPUT_SUBJECT).performTextInput("苏晚")
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_INPUT_DESC).performTextInput("右手缠白纱布")
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_INPUT_END_EPISODE).performTextInput("6")
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_CONFIRM_ADD_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("苏晚" to 6), addedWithEnd)
        composeRule.onNodeWithText("第3-6集").assertIsDisplayed()
    }

    @Test
    fun crashLoggerSanitizesSecretsAndRotatesMaxFiveFiles() {
        val raw = """
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secretpayload.sig
            OpenAI key: sk-proj-9876543210abcdef
            URL: https://api.example.com/v1/render?api_key=MY_API_KEY_123&token=TOK_999&signature=SIG_888
            JSON: {"api_key": "JSON_KEY_456", "token": "JSON_TOK_789", "signature": "JSON_SIG_000"}
        """.trimIndent()

        val sanitized = HuangguoApp.sanitizeCrashLog(raw)
        assertFalse(sanitized.contains("secretpayload"))
        assertFalse(sanitized.contains("9876543210abcdef"))
        assertFalse(sanitized.contains("MY_API_KEY_123"))
        assertFalse(sanitized.contains("TOK_999"))
        assertFalse(sanitized.contains("SIG_888"))
        assertFalse(sanitized.contains("JSON_KEY_456"))
        assertFalse(sanitized.contains("JSON_TOK_789"))
        assertFalse(sanitized.contains("JSON_SIG_000"))
        assertTrue(sanitized.contains("Bearer ***REDACTED***"))
        assertTrue(sanitized.contains("sk-***REDACTED***"))

        val fakeFilesDir = tempFolder.newFolder("app_files")
        for (i in 1..7) {
            HuangguoApp.writeSanitizedCrashLog(
                appFilesDir = fakeFilesDir,
                rawReport = "Crash #$i Bearer secret_token_$i",
                nowMs = 1_700_000_000_000L + i * 1_000L
            )
        }

        val crashLogsDir = File(fakeFilesDir, HuangguoApp.CRASH_LOGS_DIR_NAME)
        val keptNames = crashLogsDir.listFiles()?.map { it.name }?.sorted().orEmpty()
        assertEquals(5, keptNames.size)
        assertFalse("Oldest log 1 should be pruned", keptNames.contains("crash_1700000001000.log"))
        assertFalse("Oldest log 2 should be pruned", keptNames.contains("crash_1700000002000.log"))
        assertTrue("Newest log 7 should remain", keptNames.contains("crash_1700000007000.log"))

        val lastCrashText = File(fakeFilesDir, HuangguoApp.CRASH_LOG_FILE_NAME).readText(Charsets.UTF_8)
        assertTrue(lastCrashText.contains("Crash #7"))
        assertFalse(lastCrashText.contains("secret_token_7"))
    }
}
