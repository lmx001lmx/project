package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.data.local.AndroidKeystoreCipher
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
import com.huangguo.drama.ui.components.DramaPosterArtwork
import com.huangguo.drama.ui.components.resolveValidCoverModel
import com.huangguo.drama.ui.theater.TheaterScreen
import com.huangguo.drama.ui.theater.VerticalPlayerScreen
import com.huangguo.drama.ui.theater.isValidPlayableUri
import com.huangguo.drama.ui.theater.resolveInitialPageIndex
import com.huangguo.drama.ui.theme.HuangguoTheme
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

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class TheaterPlayerAndCryptoAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    // region KeystoreCrypto audit tests

    @Test
    fun keystoreCryptoRoundTripPreservesAsciiAndUnicodeSecrets() {
        val cipher = AndroidKeystoreCipher(allowPlaintextFallback = true)
        val asciiSecret = "sk-seedance-2026-audit-987654"
        val unicodePayload = """{"apiKey":"sk-中文密钥-🎉","provider":"kling"}"""

        val encAscii = cipher.encrypt(asciiSecret)
        val encUnicode = cipher.encrypt(unicodePayload)

        assertTrue(encAscii.isNotBlank())
        assertTrue(encUnicode.isNotBlank())
        assertEquals(asciiSecret, cipher.decrypt(encAscii))
        assertEquals(unicodePayload, cipher.decrypt(encUnicode))
    }

    @Test
    fun keystoreCryptoHandlesEmptyAndWhitespaceSafely() {
        val fallbackCipher = AndroidKeystoreCipher(allowPlaintextFallback = true)
        val strictCipher = AndroidKeystoreCipher(allowPlaintextFallback = false)

        assertEquals("", fallbackCipher.encrypt(""))
        assertEquals("", fallbackCipher.encrypt("   \t\n "))
        assertEquals("", fallbackCipher.decrypt(""))
        assertEquals("", fallbackCipher.decrypt("   \t\n "))

        assertEquals("", strictCipher.encrypt(""))
        assertEquals("", strictCipher.encrypt("   "))
        assertEquals("", strictCipher.decrypt(""))
        assertEquals("", strictCipher.decrypt("   "))
    }

    @Test
    fun keystoreCryptoDegradesCorruptedAndWrongPrefixCiphertextsSafely() {
        val strictCipher = AndroidKeystoreCipher(allowPlaintextFallback = false)
        val fallbackCipher = AndroidKeystoreCipher(allowPlaintextFallback = true)

        // Empty payloads after valid prefixes
        assertEquals("", strictCipher.decrypt("enc_v1:"))
        assertEquals("", strictCipher.decrypt("enc_v1:   "))
        assertEquals("", fallbackCipher.decrypt("b64_v1:"))

        // Invalid Base64 payloads
        assertEquals("", strictCipher.decrypt("enc_v1:!!!not-valid-base64!!!"))
        assertEquals("", fallbackCipher.decrypt("b64_v1:@@@invalid-base64@@@"))

        // Truncated AES-GCM payload (shorter than 12-byte IV + 16-byte GCM tag = 28 bytes)
        assertEquals("", strictCipher.decrypt("enc_v1:AQIDBAUGBwgJCgsMDQ4PEA==")) // 16 bytes < 28 bytes
        assertEquals("", strictCipher.decrypt("enc_v1:AQID"))

        // Unknown versioned ciphertext envelope prefixes must not leak as plaintext
        assertEquals("", strictCipher.decrypt("enc_v2:c2VjcmV0"))
        assertEquals("", fallbackCipher.decrypt("b64_v2:c2VjcmV0"))
        assertEquals("", strictCipher.decrypt("enc_v0:deadbeef"))

        // Plaintext fallback envelope rejected when fallback is disabled
        assertEquals("", strictCipher.decrypt("b64_v1:c2VjcmV0"))
    }

    @Test
    fun keystoreCryptoPreservesLegacyPlaintextCompatibility() {
        val cipher = AndroidKeystoreCipher(allowPlaintextFallback = false)
        val legacyKey = "sk-legacy-unencrypted-key-123"
        val legacyJson = """{"provider":"seedance","apiKey":"sk-old"}"""

        assertEquals(legacyKey, cipher.decrypt(legacyKey))
        assertEquals(legacyJson, cipher.decrypt(legacyJson))
    }

    // endregion

    // region TheaterScreen & CommonComponents audit tests

    @Test
    fun theaterScreenEmptyListRendersFallbackAndWorkbenchAction() {
        var goToWorkbenchCount = 0

        composeRule.setContent {
            HuangguoTheme {
                TheaterScreen(
                    dramas = emptyList(),
                    onPlayDrama = {},
                    onToggleFollow = {},
                    onRemixToWorkbench = {},
                    onGoToWorkbench = { goToWorkbenchCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("共 0 部").assertIsDisplayed()
        composeRule.onNodeWithText("暂无匹配短剧").assertIsDisplayed()
        composeRule.onNodeWithText("立即前往工作台").performClick()
        assertEquals(1, goToWorkbenchCount)
    }

    @Test
    fun theaterScreenSearchNoResultsShowsEmptyStateAndResetsCleanly() {
        val sample = sampleDrama(id = "d_search_1", title = "暴雨夜霸总归来", isUserCreated = true)

        composeRule.setContent {
            HuangguoTheme {
                TheaterScreen(
                    dramas = listOf(sample),
                    onPlayDrama = {},
                    onToggleFollow = {},
                    onRemixToWorkbench = {},
                    onGoToWorkbench = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextInput("不存在的绝密关键词XYZ")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("共 0 部").assertIsDisplayed()
        composeRule.onNodeWithText("暂无匹配短剧").assertIsDisplayed()
        composeRule.onNodeWithText("重置筛选").assertIsDisplayed()

        composeRule.onNodeWithText("重置筛选").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("共 1 部").assertIsDisplayed()
        composeRule.onAllNodesWithText("暴雨夜霸总归来").onFirst().assertIsDisplayed()
    }

    @Test
    fun theaterScreenHandlesUserBadgeCallbacksAndInvalidCoverFallbacks() {
        assertNull(resolveValidCoverModel(null))
        assertNull(resolveValidCoverModel(""))
        assertNull(resolveValidCoverModel("   "))
        assertNull(resolveValidCoverModel("invalid://cover"))
        assertNull(resolveValidCoverModel("file://"))
        assertNull(resolveValidCoverModel("/nonexistent/path/missing_cover.png"))
        assertNotNull(resolveValidCoverModel("https://cdn.example.com/poster.jpg"))

        var followToggled = 0
        composeRule.setContent {
            HuangguoTheme {
                DramaPosterArtwork(
                    title = "",
                    modelBadge = "",
                    episodeLabel = "更新至1集 / 共10集",
                    rating = Float.NaN,
                    colorStart = 0L,
                    colorEnd = 0L,
                    rankNumber = 0,
                    isUserCreated = true,
                    isFollowed = false,
                    onToggleFollow = { followToggled++ },
                    coverUri = "/nonexistent/path/missing_cover.png"
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("未命名短剧").assertIsDisplayed()
        composeRule.onNodeWithText("AI短剧").assertIsDisplayed()
        composeRule.onNodeWithText("工作台新作").assertIsDisplayed()
        composeRule.onNodeWithText("TOP 0").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("追剧").performClick()
        assertEquals(1, followToggled)
    }

    // endregion

    // region VerticalPlayerScreen audit tests

    @Test
    fun verticalPlayerEmptyEpisodesShowsFallbackAndBackCallback() {
        var backClicked = false

        composeRule.setContent {
            HuangguoTheme {
                VerticalPlayerScreen(
                    dramas = emptyList(),
                    allEpisodes = emptyList(),
                    readyVideoUris = emptySet(),
                    initialDramaId = "d_empty",
                    initialEpisodeIndex = -1,
                    showBackButton = true,
                    onBack = { backClicked = true },
                    onToggleFollow = {},
                    onToggleLikeEpisode = {},
                    onSendDanmaku = { _, _ -> },
                    onRecordWatch = { _, _ -> },
                    onRemixToWorkbench = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("暂无可播放剧集，请前往工作台生成短剧！").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("返回").performClick()
        assertTrue(backClicked)
    }

    @Test
    fun resolveInitialPageIndexClampsNegativeAndOversizedBounds() {
        val episodes = listOf(
            sampleEpisode("ep1", "d1", 1, "第一集开篇"),
            sampleEpisode("ep2", "d1", 2, "第二集反转"),
            sampleEpisode("ep3", "d1", 3, "第三集终局")
        )

        assertEquals(0, resolveInitialPageIndex(emptyList(), "d1", 1, 2))
        assertEquals(0, resolveInitialPageIndex(episodes, "d1", null, -5))
        assertEquals(2, resolveInitialPageIndex(episodes, "d1", null, 99))
        assertEquals(1, resolveInitialPageIndex(episodes, "d1", null, 1))
        assertEquals(0, resolveInitialPageIndex(episodes, "d1", -3, null))
        assertEquals(0, resolveInitialPageIndex(episodes, "d1", 999, null))
        assertEquals(2, resolveInitialPageIndex(episodes, "d1", 3, null))
    }

    @Test
    fun verticalPlayerClampsOutOfBoundsInitialEpisodeIndexWithoutCrashing() {
        val drama = sampleDrama(id = "d_bounds", title = "越界保护测试剧")
        val episodes = listOf(
            sampleEpisode("ep_b1", drama.id, 1, "雨夜开局", "/nonexistent/b1.mp4"),
            sampleEpisode("ep_b2", drama.id, 2, "终章对决", "/nonexistent/b2.mp4")
        )

        composeRule.setContent {
            HuangguoTheme {
                VerticalPlayerScreen(
                    dramas = listOf(drama),
                    allEpisodes = episodes,
                    readyVideoUris = emptySet(),
                    initialDramaId = drama.id,
                    initialEpisodeIndex = 99,
                    showBackButton = true,
                    onBack = {},
                    onToggleFollow = {},
                    onToggleLikeEpisode = {},
                    onSendDanmaku = { _, _ -> },
                    onRecordWatch = { _, _ -> },
                    onRemixToWorkbench = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("第2集 · 终章对决", substring = true).assertIsDisplayed()
    }

    @Test
    fun verticalPlayerMissingLocalMp4ShowsFallbackHandlesBackAndValidatesDanmaku() {
        assertFalse(isValidPlayableUri(""))
        assertFalse(isValidPlayableUri("   "))
        assertFalse(isValidPlayableUri("file://"))
        assertFalse(isValidPlayableUri("http://"))
        assertFalse(isValidPlayableUri("https://"))
        assertFalse(isValidPlayableUri("invalid-uri"))
        assertTrue(isValidPlayableUri("/tmp/demo.mp4"))
        assertTrue(isValidPlayableUri("https://cdn.example.com/demo.mp4"))

        val drama = sampleDrama(id = "d_missing", title = "本地片源缺失剧")
        val ep = sampleEpisode("ep_m1", drama.id, 1, "高能开场", "/nonexistent/path/missing_audit.mp4")
        var backClicked = false
        val sentDanmaku = mutableListOf<String>()

        composeRule.setContent {
            HuangguoTheme {
                VerticalPlayerScreen(
                    dramas = listOf(drama),
                    allEpisodes = listOf(ep),
                    readyVideoUris = emptySet(),
                    initialDramaId = drama.id,
                    initialEpisodeIndex = -3,
                    showBackButton = true,
                    onBack = { backClicked = true },
                    onToggleFollow = {},
                    onToggleLikeEpisode = {},
                    onSendDanmaku = { _, text -> sentDanmaku += text },
                    onRecordWatch = { _, _ -> },
                    onRemixToWorkbench = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("视频暂无法播放").assertIsDisplayed()
        composeRule.onNodeWithText("本地成片文件不存在或已损坏").assertIsDisplayed()
        composeRule.onNodeWithText("重试").assertIsDisplayed()

        // Blank danmaku must be rejected
        composeRule.onNode(hasSetTextAction()).performTextInput("   ")
        composeRule.onNodeWithContentDescription("发送弹幕").performClick()
        composeRule.waitForIdle()
        assertTrue(sentDanmaku.isEmpty())

        // Trimmed non-blank danmaku is sent
        composeRule.onNode(hasSetTextAction()).performTextInput("  反转太绝了  ")
        composeRule.onNodeWithContentDescription("发送弹幕").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("反转太绝了"), sentDanmaku)

        // Back button callback works
        composeRule.onNodeWithText("返回").performClick()
        assertTrue(backClicked)
    }

    // endregion

    private fun sampleDrama(
        id: String,
        title: String,
        isUserCreated: Boolean = false
    ) = TheaterDramaItem(
        id = id,
        title = title,
        subtitle = "高能竖屏短剧测试副标题",
        genre = DramaGenre.DOMINEERING_CEO,
        totalEpisodes = 12,
        updatedEpisodes = 2,
        rating = 9.7f,
        hotScoreLabel = "1500万热度",
        modelBadge = "Seedance 2.0",
        coverPaletteStart = 0xFFFFB800,
        coverPaletteEnd = 0xFFEA580C,
        isUserCreated = isUserCreated
    )

    private fun sampleEpisode(
        id: String,
        dramaId: String,
        episodeNumber: Int,
        title: String,
        videoUri: String = "/nonexistent/sample_$episodeNumber.mp4"
    ) = TheaterEpisodeItem(
        id = id,
        dramaId = dramaId,
        episodeNumber = episodeNumber,
        title = title,
        synopsis = "三秒抓眼反转剧情",
        videoUri = videoUri,
        modelLabel = "Seedance · 9:16"
    )
}
