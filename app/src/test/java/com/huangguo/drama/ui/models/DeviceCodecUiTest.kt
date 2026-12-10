package com.huangguo.drama.ui.models

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.huangguo.drama.media.CodecCapabilityInfo
import com.huangguo.drama.media.DeviceCodecDiagnostics
import com.huangguo.drama.media.DeviceCodecReport
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class DeviceCodecUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun clickProbeButton_runsDiagnosticsAndRendersReport() {
        var probeCount = 0

        composeRule.setContent {
            HuangguoTheme {
                var report by remember { mutableStateOf<DeviceCodecReport?>(null) }
                DeviceCodecDiagnosticsCard(
                    report = report,
                    onRunProbe = {
                        probeCount += 1
                        report = DeviceCodecDiagnostics.probeDeviceCodecs()
                    }
                )
            }
        }

        composeRule.onNodeWithText("设备硬件编解码体检").assertIsDisplayed()
        composeRule.onNodeWithText("检测本机编解码能力").assertIsDisplayed()
        composeRule.onNodeWithText("尚未检测本机编解码器", substring = true).assertIsDisplayed()

        composeRule.onNodeWithText("检测本机编解码能力").performClick()
        composeRule.waitForIdle()

        assertEquals(1, probeCount)
        composeRule.onNodeWithText("重新检测").assertIsDisplayed()
        composeRule.onNodeWithText("最高安全上限", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("H.264").assertIsDisplayed()
        composeRule.onNodeWithText("HEVC").assertIsDisplayed()
        composeRule.onNodeWithText("AAC").assertIsDisplayed()
    }

    @Test
    fun hardwareReport_rendersHardwareAccelerationAndNoDowngradeAdvice() {
        val hwReport = DeviceCodecDiagnostics.buildReportFromCapabilities(
            h264 = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_H264,
                    codecName = "c2.qti.avc.encoder",
                    isHardwareAccelerated = true,
                    maxWidth = 3840,
                    maxHeight = 2160,
                    maxFrameRate = 60,
                    maxBitrateBps = 100_000_000
                )
            ),
            hevc = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_HEVC,
                    codecName = "c2.qti.hevc.encoder",
                    isHardwareAccelerated = true,
                    maxWidth = 3840,
                    maxHeight = 2160,
                    maxFrameRate = 60,
                    maxBitrateBps = 100_000_000
                )
            ),
            aac = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_AAC,
                    codecName = "c2.android.aac.encoder",
                    isHardwareAccelerated = false,
                    maxWidth = 0,
                    maxHeight = 0,
                    maxFrameRate = 0,
                    maxBitrateBps = 512_000
                )
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                DeviceCodecDiagnosticsCard(
                    report = hwReport,
                    onRunProbe = {}
                )
            }
        }

        composeRule.onNodeWithText("硬编加速可用").assertIsDisplayed()
        composeRule.onNodeWithText("最高安全上限 3840x2160@60fps").assertIsDisplayed()
        composeRule.onAllNodesWithText("硬编支持 (1)").assertCountEquals(2)
        composeRule.onNodeWithText("软编可用 (1)").assertIsDisplayed()
        composeRule.onNodeWithText("合片建议：支持 1920x1080@60fps 硬编直出，无需降级").assertIsDisplayed()
    }

    @Test
    fun softwareFallbackReport_rendersDowngradeWarningAndSafeResolution() {
        val swReport = DeviceCodecDiagnostics.buildReportFromCapabilities(
            h264 = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_H264,
                    codecName = "c2.android.avc.encoder",
                    isHardwareAccelerated = false,
                    maxWidth = 1280,
                    maxHeight = 720,
                    maxFrameRate = 30,
                    maxBitrateBps = 4_000_000
                )
            ),
            hevc = emptyList(),
            aac = listOf(
                CodecCapabilityInfo(
                    mimeType = DeviceCodecDiagnostics.MIME_AAC,
                    codecName = "c2.android.aac.encoder",
                    isHardwareAccelerated = false,
                    maxWidth = 0,
                    maxHeight = 0,
                    maxFrameRate = 0,
                    maxBitrateBps = 128_000
                )
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                DeviceCodecDiagnosticsCard(
                    report = swReport,
                    onRunProbe = {}
                )
            }
        }

        composeRule.onNodeWithText("软编降级兜底").assertIsDisplayed()
        composeRule.onNodeWithText("最高安全上限 1280x720@30fps").assertIsDisplayed()
        composeRule.onNodeWithText("仅软编 (1)").assertIsDisplayed()
        composeRule.onNodeWithText("不支持").assertIsDisplayed()
        composeRule.onNodeWithText("合片降级建议：仅检测到软件编码器，建议降级至 1280x720@30fps 导出").assertIsDisplayed()
    }
}
