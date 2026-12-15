package com.huangguo.drama.ui.agent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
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
                AgentModelProfileEditorDialog(
                    initialProfile = customGatewayProfile,
                    templateProfile = null,
                    boundSlots = setOf(AgentModelSlot.DIRECTOR),
                    seedHasKey = true,
                    siblings = emptyList(),
                    saving = false,
                    onDismiss = {},
                    onConfirm = { profile, key -> savedProfile = profile; assertNull(key) },
                    onProbeProvider = null
                )
            }
        }

        compose.onNodeWithText("思考模式（Thinking）").assertIsDisplayed()
        compose.onNode(isToggleable()).assertIsOff().performClick()
        compose.onNodeWithText("High").performClick()
        compose.onNodeWithText("保存配置").performClick()

        compose.runOnIdle {
            assertEquals(true, savedProfile?.thinkingEnabled)
            assertEquals(AgentThinkingEffort.HIGH, savedProfile?.thinkingEffort)
            assertEquals(customGatewayProfile.modelName, savedProfile?.modelName)
        }
    }

    @Test
    fun maxTokensCanBeUnsetOrExceedTheOldClientLimit() {
        val savedProfiles = mutableListOf<AgentModelProfile>()
        var dialogProfile by mutableStateOf(customGatewayProfile)
        compose.setContent {
            HuangguoTheme {
                key(dialogProfile) {
                    AgentModelProfileEditorDialog(
                        initialProfile = dialogProfile,
                        templateProfile = null,
                        boundSlots = setOf(AgentModelSlot.DIRECTOR),
                        seedHasKey = true,
                        siblings = emptyList(),
                        saving = false,
                        onDismiss = {},
                        onConfirm = { profile, _ ->
                            savedProfiles += profile
                            dialogProfile = profile
                        },
                        onProbeProvider = null
                    )
                }
            }
        }

        compose.onNodeWithText("高级参数（并发 / RPM / 超时 / 温度 / Max Tokens）").performScrollTo().performClick()
        compose.onNodeWithTag("agentMaxTokensInput").performScrollTo().assertTextEquals("8192").performTextClearance()
        compose.onNodeWithText("保存配置").performClick()
        compose.runOnIdle { assertEquals(0, savedProfiles.single().maxTokens) }

        compose.onNodeWithText("高级参数（并发 / RPM / 超时 / 温度 / Max Tokens）").performScrollTo().performClick()
        compose.onNodeWithTag("agentMaxTokensInput").performScrollTo().assertTextEquals("").performTextInput("1000000")
        compose.onNodeWithText("保存配置").performClick()
        compose.runOnIdle { assertEquals(1_000_000, savedProfiles.last().maxTokens) }
    }

    @Test
    fun directorCardShowsThinkingForCustomGatewayWithoutOpeningEditor() {
        var savedProfile: AgentModelProfile? = null
        compose.setContent {
            HuangguoTheme {
                AgentModelSettingsScreen(
                    registryState = AgentModelRegistryState(
                        profiles = listOf(customGatewayProfile),
                        assignments = mapOf(AgentModelSlot.DIRECTOR to customGatewayProfile.id)
                    ),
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

    @Test
    fun customGatewayEditorShowsDirectorThinkingBelowModelId() {
        compose.setContent {
            HuangguoTheme {
                AgentModelSettingsScreen(
                    registryState = AgentModelRegistryState(
                        profiles = listOf(customGatewayProfile),
                        assignments = mapOf(AgentModelSlot.DIRECTOR to customGatewayProfile.id)
                    ),
                    configuredKeyAliases = setOf(customGatewayProfile.apiKeyAlias),
                    onBack = {},
                    onSaveProfile = { _, _ -> Result.success(Unit) },
                    onDeleteProfile = { Result.success(Unit) },
                    onAssignSlot = { _, _ -> Result.success(Unit) }
                )
            }
        }

        compose.onNodeWithContentDescription("编辑当前模型").performClick()
        compose.onNodeWithText("思考模式（Thinking）").assertIsDisplayed()
        compose.onNode(isToggleable()).fetchSemanticsNode().config[SemanticsProperties.ToggleableState]
            .let { assertEquals(ToggleableState.Off, it) }
    }
}
