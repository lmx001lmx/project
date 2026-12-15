package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import com.huangguo.drama.work.BatchGenerationWorker
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class WorkbenchSearchAndModelProbeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun workbenchSearchFiltersProjectsAndDisplaysLongFormNovelTemplates() {
        val projects = listOf(
            DramaProject(
                id = "p_search_1",
                title = "长安十二时辰：上元案",
                genre = DramaGenre.ANCIENT_MYSTERY,
                logline = "朝堂财政危机与首辅变法博弈"
            ),
            DramaProject(
                id = "p_search_2",
                title = "三体：红岸往事",
                genre = DramaGenre.CYBER_SCI_FI,
                logline = "深夜雷达峰向四光年外深空发送文明信号"
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                WorkbenchProjectsScreen(
                    projects = projects,
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    onOpenProject = {},
                    onCreateProject = { _, _, _, _, _ -> },
                    onDeleteProject = {},
                    onGoToModelHub = {}
                )
            }
        }

        // Verify upgraded long-form novel genre templates
        composeRule.onNodeWithText("长篇小说影视化立项模板").assertIsDisplayed()
        composeRule.onNodeWithText("历史正剧").assertIsDisplayed()
        composeRule.onNodeWithText("都市悬疑").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction())[1]
            .performScrollToNode(hasText("硬核科幻"))
        composeRule.onNodeWithText("硬核科幻").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction())[1]
            .performScrollToNode(hasText("民国谍战"))
        composeRule.onNodeWithText("民国谍战").assertIsDisplayed()

        // Filter bookshelf projects by keyword in logline/title
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("搜索书架项目"))
        composeRule.onNodeWithText("搜索书架项目").performTextInput("红岸")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("我的影视项目 (1/2)").assertIsDisplayed()
        composeRule.onNodeWithText("三体：红岸往事").assertIsDisplayed()
        composeRule.onNodeWithText("长安十二时辰：上元案").assertDoesNotExist()

        // Clear search keyword restores all projects
        composeRule.onNodeWithContentDescription("清空搜索").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("我的影视项目 (2)").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText("长安十二时辰：上元案"))
        composeRule.onNodeWithText("长安十二时辰：上元案").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText("三体：红岸往事"))
        composeRule.onNodeWithText("三体：红岸往事").assertIsDisplayed()
    }

    @Test
    fun modelHubProbesImageAndLlmConnectivityAndClearsLogsWithFeedback() {
        var imageProbeCount = 0
        var llmProbeCount = 0
        var clearLogsCount = 0

        val logs = listOf(
            TaskLogEntry(
                id = "log_probe_1",
                timestamp = 1_700_000_000_000L,
                providerName = "DeepSeek",
                shotId = "llm_probe",
                action = "PROBE",
                httpCode = 200,
                success = true,
                message = "编剧接口握手成功"
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = logs,
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw UnsupportedOperationException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {},
                    imageConfig = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
                    onProbeImageConnectivity = {
                        imageProbeCount++
                        Result.success("Seedream API 200 OK (128ms)")
                    },
                    onProbeLlmConnectivity = {
                        llmProbeCount++
                        Result.success("DeepSeek Chat 200 OK (95ms)")
                    },
                    onClearModelLogs = {
                        clearLogsCount++
                        3
                    }
                )
            }
        }

        // 1. Switch to 「生图 & 图床」 tab and trigger image connectivity probe
        composeRule.onNodeWithText("生图 & 图床").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("测试生图连通性"))
        composeRule.onNodeWithText("测试生图连通性").performClick()
        composeRule.waitForIdle()

        assertEquals(1, imageProbeCount)
        composeRule.onNodeWithText("生图连通性正常：Seedream API 200 OK (128ms)").assertIsDisplayed()

        // 2. Switch to 「编剧/语音 & 日志」 tab and trigger LLM connectivity probe
        composeRule.onNodeWithText("编剧/语音 & 日志").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("测试编剧连通性"))
        composeRule.onNodeWithText("测试编剧连通性").performClick()
        composeRule.waitForIdle()

        assertEquals(1, llmProbeCount)
        composeRule.onNodeWithText("编剧连通性正常：DeepSeek Chat 200 OK (95ms)").assertIsDisplayed()

        // 3. Scroll to logs section and click 「清空日志」
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("清空日志"))
        composeRule.onNodeWithText("清空日志").performClick()
        composeRule.waitForIdle()

        assertEquals(1, clearLogsCount)
        composeRule.onNodeWithText("已清空 3 条模型调用日志").assertIsDisplayed()
    }

    @Test
    fun generationQueueDisplaysAutoProduceProjectBadge() {
        val tasks = listOf(
            QueueTaskItem(
                id = "work-proj-1",
                title = "全书后台多章连制 · 三体：红岸往事",
                stateLabel = "执行中 · 第2/6章",
                progressPercent = 35,
                isRunning = true,
                workMode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                GenerationQueueScreen(
                    activeTasks = tasks,
                    taskLogs = emptyList(),
                    projects = emptyList(),
                    onCancelTask = {},
                    onOpenProject = {},
                    onGoToModelHub = {},
                    onGoToWorkbench = {}
                )
            }
        }

        composeRule.onNodeWithText("全书后台多章连制").assertIsDisplayed()
        composeRule.onNodeWithText("全书后台多章连制 · 三体：红岸往事").assertIsDisplayed()
    }

    @Test
    fun workbenchDuplicateProjectAndImportZipButtonsRenderAndTriggerCallback() {
        var duplicatedProjectId: String? = null
        val projects = listOf(
            DramaProject(
                id = "p_clone_1",
                title = "庆余年：京都夜雨",
                genre = DramaGenre.ANCIENT_MYSTERY,
                logline = "澹州少年入京揭开内库与监察院秘辛"
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                WorkbenchProjectsScreen(
                    projects = projects,
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    onOpenProject = {},
                    onCreateProject = { _, _, _, _, _ -> },
                    onDeleteProject = {},
                    onGoToModelHub = {},
                    onDuplicateProject = { projId ->
                        duplicatedProjectId = projId
                        Result.success(
                            DramaProject(
                                id = "p_clone_1_copy",
                                title = "庆余年：京都夜雨 (副本)",
                                genre = DramaGenre.ANCIENT_MYSTERY,
                                logline = "澹州少年入京揭开内库与监察院秘辛"
                            )
                        )
                    },
                    onImportPortableZip = { Result.failure(UnsupportedOperationException()) }
                )
            }
        }

        composeRule.onNodeWithText("导入工程包 (.zip)").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("克隆"))
        composeRule.onNodeWithText("克隆").performClick()
        composeRule.waitForIdle()

        assertEquals("p_clone_1", duplicatedProjectId)
        composeRule.onNodeWithText("已克隆项目：庆余年：京都夜雨 (副本)").assertIsDisplayed()
    }

    @Test
    fun modelHubProbesImageHostAndTtsConnectivity() {
        var hostProbeCount = 0
        var ttsProbeCount = 0

        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw UnsupportedOperationException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {},
                    onProbeImageHostConnectivity = {
                        hostProbeCount++
                        Result.success("Litterbox 200 OK (110ms)")
                    },
                    onProbeTtsConnectivity = {
                        ttsProbeCount++
                        Result.success("CosyVoice 200 OK (142ms)")
                    }
                )
            }
        }

        // 1. 「生图 & 图床」 tab -> 「测试图床连通性」
        composeRule.onNodeWithText("生图 & 图床").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("测试图床连通性"))
        composeRule.onNodeWithText("测试图床连通性").performClick()
        composeRule.waitForIdle()

        assertEquals(1, hostProbeCount)
        composeRule.onNodeWithText("图床连通性正常：Litterbox 200 OK (110ms)").assertIsDisplayed()

        // 2. 「编剧/语音 & 日志」 tab -> 「测试配音连通性」
        composeRule.onNodeWithText("编剧/语音 & 日志").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("测试配音连通性"))
        composeRule.onNodeWithText("测试配音连通性").performClick()
        composeRule.waitForIdle()

        assertEquals(1, ttsProbeCount)
        composeRule.onNodeWithText("配音连通性正常：CosyVoice 200 OK (142ms)").assertIsDisplayed()
    }

    @Test
    fun modelHubStorageManagementAndCrashLogDiagnostics() {
        var inspectCount = 0
        var cleanupCount = 0
        var clearCrashCount = 0

        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw UnsupportedOperationException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {},
                    onInspectStorageUsage = {
                        inspectCount++
                        StorageUsageReport(
                            exportedVideosBytes = 10L * 1024L * 1024L,
                            shotClipsBytes = 4L * 1024L * 1024L,
                            visualAssetsBytes = 2L * 1024L * 1024L,
                            audioBytes = 1L * 1024L * 1024L,
                            tempFilesBytes = 3L * 1024L * 1024L,
                            totalBytes = 20L * 1024L * 1024L,
                            fileCount = 18
                        )
                    },
                    onCleanupOrphanedTempFiles = {
                        cleanupCount++
                        Result.success(2L * 1024L * 1024L)
                    },
                    lastCrashLog = "java.lang.IllegalStateException: MediaCodec init failed\n\tat com.huangguo.drama.media.Test(Test.kt:12)",
                    onClearCrashLog = { clearCrashCount++ }
                )
            }
        }

        composeRule.onNodeWithText("编剧/语音 & 日志").performClick()
        composeRule.waitForIdle()

        // 1. Storage management card: scan & cleanup
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("本地存储管理"))
        composeRule.onNodeWithText("扫描占用").performClick()
        composeRule.waitForIdle()

        assertEquals(1, inspectCount)
        composeRule.onNodeWithText("成片导出").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("临时缓存").performScrollTo().assertIsDisplayed()

        // The scan expands the storage report above the controls.
        composeRule.onNodeWithText("清理孤立临时缓存").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, cleanupCount)
        assertEquals(2, inspectCount)
        composeRule.onNodeWithText("已清理孤立临时缓存：释放 2.00 MB").assertIsDisplayed()

        // 2. Crash log diagnostics card: render & clear
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("复制崩溃日志"))
        composeRule.onNodeWithText("复制崩溃日志").assertIsDisplayed()
        composeRule.onNodeWithText("清除日志").performClick()
        composeRule.waitForIdle()

        assertEquals(1, clearCrashCount)
        composeRule.onNodeWithText("运行正常，无崩溃记录").assertIsDisplayed()
    }

    @Test
    fun modelHubCrashLogDisplaysHealthyStateWhenEmpty() {
        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw UnsupportedOperationException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {},
                    lastCrashLog = ""
                )
            }
        }

        composeRule.onNodeWithText("编剧/语音 & 日志").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("真机崩溃日志诊断"))
        composeRule.onNodeWithText("运行正常，无崩溃记录").assertIsDisplayed()
    }
}
