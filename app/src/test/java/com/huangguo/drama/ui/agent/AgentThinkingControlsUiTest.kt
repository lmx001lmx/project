package com.huangguo.drama.ui.agent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentThinkingEffort
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class AgentThinkingControlsUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val customGatewayProfile = AgentModelProfile(
        id = "profile_custom_gateway",
        name = "自定义中转模型",
        providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://gateway.example.com/v1",
        modelName = "antigravity-bridge/gemini-4-hydrogen",
        apiKeyAlias = "key_gateway_test"
    )

    @Test
    fun customGatewayEditorShowsAndSavesOptInThinkingControls() {
        var savedProfile: AgentModelProfile? = null
        compose.setContent {
            HuangguoTheme {
                AgentModelSettingsScreen(
                    registryState = registryWith(customGatewayProfile),
                    configuredKeyAliases = setOf(customGatewayProfile.apiKeyAlias),
                    onBack = {},
                    onSaveProfile = { profile, key ->
                        savedProfile = profile
                        assertNull(key)
                        Result.success(Unit)
                    },
                    onDeleteProfile = { Result.success(Unit) },
                    onAssignSlot = { _, _ -> Result.success(Unit) }
                )
            }
        }

        openDirectorEditor()
        compose.onNode(editorToggle).assertIsOff().performClick()
        compose.onNode(editorText("High")).performClick()
        compose.onNode(editorText("保存配置")).performClick()

        compose.waitUntil(timeoutMillis = 5_000) { savedProfile != null }
        assertEquals(true, savedProfile?.thinkingEnabled)
        assertEquals(AgentThinkingEffort.HIGH, savedProfile?.thinkingEffort)
        assertEquals(customGatewayProfile.modelName, savedProfile?.modelName)
    }

    @Test
    fun maxTokensCanBeUnsetOrExceedTheOldClientLimit() {
        val savedProfiles = mutableListOf<AgentModelProfile>()
        var registry by mutableStateOf(registryWith(customGatewayProfile))
        compose.setContent {
            HuangguoTheme {
                AgentModelSettingsScreen(
                    registryState = registry,
                    configuredKeyAliases = setOf(customGatewayProfile.apiKeyAlias),
                    onBack = {},
                    onSaveProfile = { profile, _ ->
                        savedProfiles += profile
                        registry = registryWith(profile)
                        Result.success(Unit)
                    },
                    onDeleteProfile = { Result.success(Unit) },
                    onAssignSlot = { _, _ -> Result.success(Unit) }
                )
            }
        }

        openDirectorEditor()
        compose.onNode(editorText("高级参数（并发 2 路 / RPM / 超时 / 温度 / Max Tokens）")).performScrollTo().performClick()
        compose.onNode(hasTestTag("agentMaxTokensInput")).performScrollTo().assert(hasText("8192") and hasSetTextAction()).performTextClearance()
        compose.onNode(editorText("保存配置")).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { savedProfiles.size == 1 }
        assertEquals(0, savedProfiles.single().maxTokens)

        openDirectorEditor()
        compose.onNode(editorText("高级参数（并发 2 路 / RPM / 超时 / 温度 / Max Tokens）")).performScrollTo().performClick()
        compose.onNode(hasTestTag("agentMaxTokensInput")).performScrollTo().assert(hasText("") and hasSetTextAction()).performTextInput("1000000")
        compose.onNode(editorText("保存配置")).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { savedProfiles.size == 2 }
        assertEquals(1_000_000, savedProfiles.last().maxTokens)
    }

    @Test
    fun manualCompactionTargetAcceptsLargeValuesAndRejectsInvalidInput() {
        var savedProfile: AgentModelProfile? = null
        var registry by mutableStateOf(registryWith(customGatewayProfile))
        compose.setContent {
            HuangguoTheme {
                AgentModelSettingsScreen(
                    registryState = registry,
                    configuredKeyAliases = setOf(customGatewayProfile.apiKeyAlias),
                    onBack = {},
                    onSaveProfile = { profile, _ ->
                        savedProfile = profile
                        registry = registryWith(profile)
                        Result.success(Unit)
                    },
                    onDeleteProfile = { Result.success(Unit) },
                    onAssignSlot = { _, _ -> Result.success(Unit) }
                )
            }
        }

        openDirectorEditor()
        compose.onNode(editorText("高级参数（并发 2 路 / RPM / 超时 / 温度 / Max Tokens）")).performScrollTo().performClick()
        val input = compose.onNode(hasTestTag("agentManualCompactionMaxCharsInput"))
        input.performScrollTo().assert(hasText("48000") and hasSetTextAction()).performTextClearance()
        compose.onNode(editorText("保存配置")).assertIsNotEnabled()
        for (invalid in listOf("0", "-1", "abc", "2147483648")) {
            input.performTextInput(invalid)
            compose.onNode(editorText("保存配置")).assertIsNotEnabled()
            input.performTextClearance()
        }
        input.performTextInput("240000")
        compose.onNode(editorText("保存配置")).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { savedProfile != null }
        assertEquals(240_000, savedProfile?.manualCompactionMaxChars)
        assertEquals(customGatewayProfile.maxTokens, savedProfile?.maxTokens)

        openDirectorEditor()
        compose.onNode(editorText("高级参数（并发 2 路 / RPM / 超时 / 温度 / Max Tokens）")).performScrollTo().performClick()
        compose.onNode(hasTestTag("agentManualCompactionMaxCharsInput")).performScrollTo()
            .assert(hasText("240000") and hasSetTextAction())
    }

    @Test
    fun directorCardShowsThinkingForCustomGatewayWithoutOpeningEditor() {
        var savedProfile: AgentModelProfile? = null
        compose.setContent {
            HuangguoTheme {
                AgentModelSettingsScreen(
                    registryState = registryWith(customGatewayProfile),
                    configuredKeyAliases = setOf(customGatewayProfile.apiKeyAlias),
                    onBack = {},
                    onSaveProfile = { profile, _ -> savedProfile = profile; Result.success(Unit) },
                    onDeleteProfile = { Result.success(Unit) },
                    onAssignSlot = { _, _ -> Result.success(Unit) }
                )
            }
        }

        compose.onNodeWithText("思考模式（Thinking）").assertIsDisplayed()
        compose.onNode(isToggleable()).assertIsOff().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { savedProfile != null }
        assertTrue(savedProfile?.thinkingEnabled == true)
        assertEquals(AgentThinkingEffort.MEDIUM, savedProfile?.thinkingEffort)
    }

    private fun registryWith(profile: AgentModelProfile) = AgentModelRegistryState(
        profiles = listOf(profile),
        assignments = mapOf(AgentModelSlot.DIRECTOR to profile.id)
    )

    private fun editorText(text: String) = hasText(text) and hasAnyAncestor(hasTestTag("agentModelProfileEditorDialog"))

    private val editorToggle = isToggleable() and hasAnyAncestor(hasTestTag("agentModelProfileEditorDialog"))

    private fun openDirectorEditor() {
        compose.onNodeWithContentDescription("编辑当前模型").performClick()
        compose.onNode(editorText("思考模式（Thinking）")).assertIsDisplayed()
        compose.onNode(editorToggle).assertIsOff()
    }
}
