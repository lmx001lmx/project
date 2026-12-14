package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class WorkbenchQueueModelHubMegaTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun workbenchDisplaysProgressSortChipsAndInlineMetadataEditor() {
        val projects = listOf(
            DramaProject(
                id = "proj_beta",
                title = "长夜难明",
                genre = DramaGenre.GOD_OF_WAR,
                logline = "尘封旧案重现江湖",
                aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                updatedAt = 2_000L
            ),
            DramaProject(
                id = "proj_alpha",
                title = "A计划：红岸纪元",
                genre = DramaGenre.CYBER_SCI_FI,
                logline = "深空雷达信号改写文明",
                aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                updatedAt = 1_000L
            )
        )
        val progressMap = mapOf(
            "proj_beta" to (1 to 4),
            "proj_alpha" to (3 to 4)
        )

        var updatedMetadata: Triple<String, String, String>? = null
        var updatedGenre: DramaGenre? = null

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
                    projectProgressMap = progressMap,
                    onUpdateProjectMetadata = { projectId, title, genre, aspectRatio ->
                        updatedMetadata = Triple(projectId, title, aspectRatio)
                        updatedGenre = genre
                        Result.success(
                            projects.first { it.id == projectId }.copy(
                                title = title,
                                genre = genre,
                                aspectRatio = aspectRatio
                            )
                        )
                    },
                    onImportNovelDocx = { _, _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onImportNovelMarkdown = { _, _, _, _, _ -> Result.failure(UnsupportedOperationException()) }
                )
            }
        }

        // Verify multi-format novel import entry button
        composeRule.onNodeWithText("导入整本小说 (.txt / .epub / .docx / .md)").assertIsDisplayed()

        // Scroll to sort chips and verify all three sort modes
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("完片进度"))
        composeRule.onNodeWithText("最近更新").assertIsDisplayed()
        composeRule.onNodeWithText("书名").assertIsDisplayed()
        composeRule.onNodeWithText("完片进度").assertIsDisplayed()

        // Switch sort mode to 完片进度 so proj_alpha (3/4 = 75%) appears first
        composeRule.onNodeWithText("完片进度").performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("已成片 3 / 4 章"))
        composeRule.onNodeWithText("已成片 3 / 4 章").assertIsDisplayed()
        composeRule.onNodeWithText("75%").assertIsDisplayed()

        // Switch sort mode to 书名
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("书名"))
        composeRule.onNodeWithText("书名").performClick()
        composeRule.waitForIdle()

        // Expand inline metadata editor on first project card (proj_alpha)
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("A计划：红岸纪元"))
        composeRule.onAllNodes(hasText("编辑")).onFirst().performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("编辑项目元数据"))
        composeRule.onNodeWithText("编辑项目元数据").assertIsDisplayed()
        composeRule.onNodeWithText("项目书名").performTextClearance()
        composeRule.onNodeWithText("项目书名").performTextInput("红岸纪元·导演剪辑版")
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("保存修改"))
        composeRule.onNodeWithText("2.39:1 宽银幕").performClick()
        composeRule.onNodeWithText("保存修改").performClick()
        composeRule.waitForIdle()

        assertEquals(
            Triple("proj_alpha", "红岸纪元·导演剪辑版", VideoAspectRatio.CINEMA_21_9.ratio),
            updatedMetadata
        )
        assertEquals(DramaGenre.CYBER_SCI_FI, updatedGenre)
        composeRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText("已更新项目：红岸纪元·导演剪辑版"))
        composeRule.onNodeWithText("已更新项目：红岸纪元·导演剪辑版").assertIsDisplayed()
    }

    @Test
    fun generationQueuePruneCompletedAndCancelAllButtonsTriggerCallbacks() {
        var pruneCount = 0
        var cancelAllCount = 0

        val tasks = listOf(
            QueueTaskItem(
                id = "work-1",
                title = "单章全自动出片 · 第1章",
                stateLabel = "执行中",
                progressPercent = 40,
                isRunning = true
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
                    onGoToWorkbench = {},
                    onPruneCompletedWork = { pruneCount++ },
                    onCancelAllWork = { cancelAllCount++ }
                )
            }
        }

        composeRule.onNodeWithText("清理已完成").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, pruneCount)
        composeRule.onNodeWithText("已清理已完成任务记录").assertDoesNotExist()

        composeRule.onNodeWithText("全部取消").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("确认取消全部后台生成任务？").assertIsDisplayed()
        composeRule.onNodeWithText("保留任务").performClick()
        composeRule.waitForIdle()
        assertEquals(0, cancelAllCount)
        composeRule.onNodeWithText("全部取消").performClick()
        composeRule.onNodeWithText("确认全部取消").performClick()
        composeRule.waitForIdle()
        assertEquals(1, cancelAllCount)
        composeRule.onNodeWithText("已取消全部后台生成任务").assertDoesNotExist()
    }

    @Test
    fun modelHubProbesVideoAndLipSyncAppliesProfilePresetConcurrencyConfigTransferAndStats() {
        var videoProbeCount = 0
        var lipSyncProbeCount = 0
        var savedConcurrency = 0
        var appliedPreset: ProductionProfilePreset? = null
        var exportedConfigCount = 0
        var importedConfigJson: String? = null

        val stats = ModelCallStats(
            totalCalls = 24,
            successCount = 21,
            failureCount = 3,
            successRatePercent = 87,
            avgDurationMs = 640L,
            byCategory = mapOf("SUBMIT" to 12, "POLL" to 12)
        )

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
                    lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.FAL_LATENTSYNC),
                    onProbeVideoConnectivity = {
                        videoProbeCount++
                        Result.success("Seedance 200 OK (180ms)")
                    },
                    onProbeLipSyncConnectivity = {
                        lipSyncProbeCount++
                        Result.success("LatentSync 200 OK (150ms)")
                    },
                    modelCallStats = stats,
                    maxVideoConcurrency = 2,
                    onSaveMaxVideoConcurrency = { limit ->
                        savedConcurrency = limit
                    },
                    onApplyProfilePreset = { preset ->
                        appliedPreset = preset
                        Result.success("已切换至「${preset.label}」")
                    },
                    onExportSanitizedConfig = {
                        exportedConfigCount++
                        """{"schemaVersion":1,"includesSecrets":false,"maxVideoConcurrency":3}"""
                    },
                    onImportConfigJson = { json ->
                        importedConfigJson = json
                        Result.success(4)
                    }
                )
            }
        }

        // 1. Production profile preset switch on Tab 0
        composeRule.onNodeWithText("一键生产档位").assertIsDisplayed()
        composeRule.onNodeWithText("低成本草稿档").assertIsDisplayed()
        composeRule.onNodeWithText("电影级正式出片档").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(ProductionProfilePreset.CINEMA_PRODUCTION, appliedPreset)
        composeRule.onNodeWithText("已切换至「电影级正式出片档」").assertIsDisplayed()

        // 2. Inline config export / import
        composeRule.onNodeWithText("配置脱敏导出 / 导入").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("导出脱敏配置").performClick()
        composeRule.waitForIdle()
        assertEquals(1, exportedConfigCount)

        composeRule.onNodeWithText("导入配置 JSON").performClick()
        composeRule.waitForIdle()
        assertTrue(importedConfigJson?.contains("schemaVersion") == true)
        composeRule.onNodeWithText("已成功导入 4 项引擎配置").assertIsDisplayed()

        // 3. Concurrency chips (1 / 2 / 3) + video connectivity probe
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("测试视频引擎连通性"))
        composeRule.onNodeWithText("3").performClick()
        composeRule.waitForIdle()
        assertEquals(3, savedConcurrency)

        composeRule.onNodeWithText("测试视频引擎连通性").performClick()
        composeRule.waitForIdle()
        assertEquals(1, videoProbeCount)
        composeRule.onNodeWithText("视频引擎连通性正常：Seedance 200 OK (180ms)").assertIsDisplayed()

        // 4. Switch to Tab 2 -> Lip-Sync probe & API Call Stats Dashboard
        composeRule.onNodeWithText("编剧/语音 & 日志").performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("测试口型连通性"))
        composeRule.onNodeWithText("测试口型连通性").performClick()
        composeRule.waitForIdle()
        assertEquals(1, lipSyncProbeCount)
        composeRule.onNodeWithText("口型连通性正常：LatentSync 200 OK (150ms)").assertIsDisplayed()

        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("API 调用统计看板"))
        composeRule.onNodeWithText("API 调用统计看板").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText("总调用数"))
        composeRule.onNodeWithText("24").assertIsDisplayed()
        composeRule.onNodeWithText("87%").assertIsDisplayed()
        composeRule.onNodeWithText("640 ms").assertIsDisplayed()
    }
}
