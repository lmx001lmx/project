package com.huangguo.drama.ui.models

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.data.DiagnosticBundleResult
import com.huangguo.drama.data.OrphanedStorageCleanupResult
import com.huangguo.drama.data.OrphanedStorageReport
import com.huangguo.drama.data.remote.CircuitState
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class Wave8ModelHubPanelsTest {

    @get:Rule
    val composeRule = createComposeRule()

    // ==================== Pure Helper Unit Tests ====================

    @Test
    fun switchingEndpointOrProviderDiscardsThePreviousFormValueAndIgnoresLateEdits() {
        val first = "https://a.example/v1"
        val second = "https://b.example/v1"
        val draft = ConnectionCredential(first, "draft-A", "a")
        assertEquals("draft-A", draft.forConnection(" $first ", "a"))
        draft.moveTo(second, "a")
        draft.edit(first, "late", "a")
        assertEquals("", draft.forConnection(second, "a"))
        draft.edit(second, "draft-B", "a")
        assertEquals("draft-B", draft.forConnection(second, "a"))
        draft.moveTo(second, "b")
        assertEquals("", draft.forConnection(second, "b"))
        draft.moveTo(first, "a")
        assertEquals("", draft.forConnection(first, "a"))
    }

    @Test
    fun endpointValidationChecksSyntaxAndAllowsLocalHttpServices() {
        listOf("http://localhost:8080/v1", "http://192.168.1.10:8000", "http://[fd00::1]:8080/v1", "https://api.example.com/v1").forEach {
            assertTrue(it, isValidHttpUrl(it))
        }
        listOf("http://.", "http:///v1", "http://bad host/v1", "https://example.com:99999", "file:///tmp/model", "http://user:pass@example.com").forEach {
            assertFalse(it, isValidHttpUrl(it))
        }
    }

    @Test
    fun formatByteSize_formatsAcrossUnits() {
        assertEquals("0 B", formatByteSize(-128L))
        assertEquals("0 B", formatByteSize(0L))
        assertEquals("512 B", formatByteSize(512L))
        assertEquals("1.0 KB", formatByteSize(1024L))
        assertEquals("1.5 KB", formatByteSize(1536L))
        assertEquals("2.50 MB", formatByteSize((2.5 * 1024 * 1024).toLong()))
        assertEquals("1.25 GB", formatByteSize((1.25 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun validatePassphrasePair_enforcesLengthAndMatch() {
        val empty = validatePassphrasePair("", "")
        assertFalse(empty.isValid)
        assertNotNull(empty.errorMessage)

        val tooShort = validatePassphrasePair("12345", "12345")
        assertFalse(tooShort.isValid)
        assertTrue(tooShort.errorMessage.orEmpty().contains("6"))

        val missingConfirm = validatePassphrasePair("secret123", "")
        assertFalse(missingConfirm.isValid)
        assertNotNull(missingConfirm.errorMessage)

        val mismatch = validatePassphrasePair("secret123", "secret456")
        assertFalse(mismatch.isValid)
        assertEquals("两次输入的口令不一致", mismatch.errorMessage)

        val valid = validatePassphrasePair("secret123", "secret123")
        assertTrue(valid.isValid)
        assertNull(valid.errorMessage)
    }

    @Test
    fun formatCooldownDuration_formatsSecondsAndMinutes() {
        assertEquals("0秒", formatCooldownDuration(0L))
        assertEquals("0秒", formatCooldownDuration(-500L))
        assertEquals("15秒", formatCooldownDuration(15_000L))
        assertEquals("2分", formatCooldownDuration(120_000L))
        assertEquals("2分5秒", formatCooldownDuration(125_000L))
    }

    // ==================== Composable UI Tests ====================

    @Test
    fun encryptedBackupCard_validatesAndInvokesExportAndImportCallbacks() {
        var exportedChars: CharArray? = null
        var importedChars: CharArray? = null

        composeRule.setContent {
            HuangguoTheme {
                Wave8EncryptedBackupCard(
                    onExportEncryptedConfig = { exportedChars = it },
                    onImportEncryptedConfig = { importedChars = it },
                    state = Wave8EncryptedBackupUiState(lastExportFileName = "backup_2026.hgcfg")
                )
            }
        }

        composeRule.onNodeWithText("加密配置备份 (.hgcfg)").assertIsDisplayed()
        composeRule.onNodeWithText("最近导出：backup_2026.hgcfg").assertIsDisplayed()

        // Mismatch should block export
        composeRule.onNodeWithText("设置加密口令（至少 6 位）").performTextInput("pass1234")
        composeRule.onNodeWithText("确认加密口令").performTextInput("pass9999")
        composeRule.onNodeWithText("导出加密配置 (.hgcfg)").performClick()
        composeRule.waitForIdle()
        assertNull(exportedChars)
        composeRule.onNodeWithText("两次输入的口令不一致").assertIsDisplayed()

        // Fix confirm passphrase and export
        composeRule.onNodeWithText("确认加密口令").performTextClearance()
        composeRule.onNodeWithText("确认加密口令").performTextInput("pass1234")
        composeRule.onNodeWithText("导出加密配置 (.hgcfg)").performClick()
        composeRule.waitForIdle()
        assertArrayEquals("pass1234".toCharArray(), exportedChars)

        // Switch to import tab and submit
        composeRule.onNodeWithText("导入恢复").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("输入 .hgcfg 解密口令").performTextInput("restoreKey88")
        composeRule.onNodeWithText("选择并导入 .hgcfg").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("确认恢复").performClick()
        composeRule.waitForIdle()
        assertArrayEquals("restoreKey88".toCharArray(), importedChars)
        importedChars = null
        composeRule.onNodeWithText("选择并导入 .hgcfg").performClick()
        composeRule.onNodeWithText("请输入解密口令").assertIsDisplayed()
        assertNull(importedChars)
    }

    @Test
    fun encryptedRestoreRequiresExplicitConfirmation() {
        var confirmed = false
        var cancelled = false
        composeRule.setContent {
            HuangguoTheme {
                ConfigOverwriteDialog(
                    encrypted = true,
                    onConfirm = { confirmed = true },
                    onDismiss = { cancelled = true }
                )
            }
        }
        composeRule.onNodeWithText("四槽绑定", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()
        composeRule.waitForIdle()
        assertTrue(cancelled)
        assertFalse(confirmed)
        composeRule.onNodeWithText("确认恢复").performClick()
        composeRule.waitForIdle()
        assertTrue(confirmed)
    }


    @Test
    fun serviceRequestCardShowsFailuresWithoutCooldownAndClearsHistory() {
        var resetProviderId: String? = null

        val statuses = listOf(
            ProviderHealthStatus(
                providerId = "seedance",
                state = CircuitState.OPEN,
                consecutiveFailures = 3,
                remainingCooldownMs = 125_000L,
                lastError = "HTTP 429 rate limit exceeded"
            ),
            ProviderHealthStatus(
                providerId = "kling",
                state = CircuitState.HALF_OPEN,
                consecutiveFailures = 1,
                remainingCooldownMs = 0L,
                lastError = ""
            ),
            ProviderHealthStatus(
                providerId = "local_demo",
                state = CircuitState.CLOSED,
                consecutiveFailures = 0,
                remainingCooldownMs = 0L,
                lastError = ""
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                Wave8CircuitBreakerCard(
                    providerStatuses = statuses,
                    onResetCircuitBreaker = { resetProviderId = it }
                )
            }
        }

        composeRule.onNodeWithText("模型服务请求记录").assertIsDisplayed()
        composeRule.onNodeWithText("正常记录 1 · 最近失败 2").assertIsDisplayed()
        composeRule.onNodeWithText("seedance").assertIsDisplayed()
        composeRule.onNodeWithText("冷却熔断").assertDoesNotExist()
        composeRule.onNodeWithText("半开试探").assertDoesNotExist()
        composeRule.onNodeWithText("HTTP 429", substring = true).assertIsDisplayed()

        composeRule.onNodeWithText("预算", substring = true).assertDoesNotExist()

        composeRule.onAllNodesWithText("清除记录")[0].performClick()
        composeRule.waitForIdle()
        assertEquals("seedance", resetProviderId)
    }

    @Test
    fun storageCleanupRequiresFreshConfirmationWhenZeroByteFilesChange() {
        val report = androidx.compose.runtime.mutableStateOf(
            OrphanedStorageReport.EMPTY.copy(orphanedFilePaths = listOf("/tmp/a.tmp"), orphanedFileCount = 1)
        )
        var cleaned: OrphanedStorageReport? = null
        composeRule.setContent {
            HuangguoTheme {
                Wave8StorageAndDiagnosticsCard(
                    state = Wave8StorageAndDiagnosticsUiState(storageReport = report.value),
                    onScanOrphanedStorage = {},
                    onCleanupOrphanedStorage = { cleaned = it },
                    onExportDiagnosticBundle = {}
                )
            }
        }
        composeRule.onNodeWithText("一键清理").performClick()
        composeRule.onNodeWithText("预计可释放 0 B", substring = true).assertIsDisplayed()
        composeRule.runOnIdle {
            report.value = report.value.copy(orphanedFilePaths = listOf("/tmp/b.tmp"))
        }
        composeRule.onNodeWithText("确认清理").assertDoesNotExist()
        assertNull(cleaned)
        composeRule.onNodeWithText("一键清理").performClick()
        composeRule.onNodeWithText("确认清理").performClick()
        composeRule.runOnIdle { assertEquals(report.value, cleaned) }
    }

    @Test
    fun storageAndDiagnosticsCard_rendersMetricsAndTriggersActions() {
        var scanCount = 0
        var cleanupCount = 0
        var exportCount = 0

        val state = Wave8StorageAndDiagnosticsUiState(
            storageReport = OrphanedStorageReport(
                orphanedFilePaths = listOf("/tmp/a.mp4", "/tmp/b.tmp"),
                orphanedFileCount = 2,
                orphanedTotalBytes = 1024L * 1024L,
                tempFileCount = 1,
                tempTotalBytes = 512L * 1024L,
                cacheFileCount = 0,
                cacheTotalBytes = 0L,
                reclaimableBytes = 1536L * 1024L
            ),
            lastCleanupResult = OrphanedStorageCleanupResult(
                deletedFileCount = 3,
                freedBytes = 2L * 1024L * 1024L
            ),
            lastDiagnosticResult = DiagnosticBundleResult(
                zipFile = File("/data/user/0/com.huangguo.drama/files/diagnostics/huangguo_diag_20261211.zip"),
                includedEntries = listOf("manifest.json", "codec_diagnostics.json", "failed_task_logs.json"),
                crashLogCount = 1,
                failedTaskCount = 4,
                totalBytes = 4096L
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                Wave8StorageAndDiagnosticsCard(
                    state = state,
                    onScanOrphanedStorage = { scanCount++ },
                    onCleanupOrphanedStorage = { confirmed ->
                        assertEquals(state.storageReport, confirmed)
                        cleanupCount++
                    },
                    onExportDiagnosticBundle = { exportCount++ }
                )
            }
        }

        composeRule.onNodeWithText("1.50 MB").assertIsDisplayed()
        composeRule.onNodeWithText("2 个").assertIsDisplayed()
        composeRule.onNodeWithText("上次清理：已删除 3 个文件，释放 2.00 MB").assertIsDisplayed()
        composeRule.onNodeWithText("已导出：huangguo_diag_20261211.zip (4.0 KB)").assertIsDisplayed()
        composeRule.onNodeWithText("包含 3 个条目 · 1 份崩溃日志 · 4 条失败任务").assertIsDisplayed()

        composeRule.onNodeWithText("扫描孤立文件").performClick()
        composeRule.onNodeWithText("一键清理").performClick()
        composeRule.onNodeWithText("本次扫描共 2 个文件，预计可释放 1.50 MB。", substring = true).assertIsDisplayed()
        assertEquals(0, cleanupCount)
        composeRule.onNodeWithText("取消").performClick()
        composeRule.waitForIdle()
        assertEquals(0, cleanupCount)
        composeRule.onNodeWithText("一键清理").performClick()
        composeRule.onNodeWithText("确认清理").performClick()
        composeRule.onNodeWithText("导出诊断包 (.zip)").performClick()
        composeRule.waitForIdle()

        assertEquals(1, scanCount)
        assertEquals(1, cleanupCount)
        assertEquals(1, exportCount)
    }
}
