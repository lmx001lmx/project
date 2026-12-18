package com.huangguo.drama.ui.agent

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AgentModelRoutingRoute(
    modelSlotStore: AgentModelSlotStore,
    agentClient: NovelAgentClient?,
    onBack: () -> Unit,
    onOpenWorkbenchEngines: (() -> Unit)? = null
) {
    val registry by modelSlotStore.registryState.collectAsState()
    val aliases by modelSlotStore.configuredKeyAliasesState.collectAsState()
    AgentModelSettingsScreen(
        registryState = registry,
        configuredKeyAliases = aliases,
        onBack = onBack,
        onOpenWorkbenchEngines = onOpenWorkbenchEngines,
        onSaveProfile = { profile, apiKey ->
            runCatchingCancellable { modelSlotStore.upsertProfile(profile, apiKey); Unit }
        },
        onDeleteProfile = { profileId ->
            runCatchingCancellable { modelSlotStore.deleteProfile(profileId); Unit }
        },
        onAssignSlot = { slot, profileId ->
            runCatchingCancellable { modelSlotStore.assignSlot(slot, profileId); Unit }
        },
        onProbeProvider = agentClient?.let { client ->
            { providerKind, baseUrl, rawKey, fallbackAlias ->
                withContext(Dispatchers.IO) {
                    val effectiveKey = rawKey?.trim()?.takeIf { it.isNotBlank() }
                        ?: fallbackAlias?.trim()?.takeIf { alias ->
                            alias.isNotBlank() && modelSlotStore.registryState.value.profiles.any {
                                it.apiKeyAlias == alias && it.sameConnection(providerKind, baseUrl)
                            }
                        }?.let { modelSlotStore.getApiKey(it) }
                        ?: ""
                    client.probeProviderModels(
                        providerKind = providerKind,
                        baseUrl = baseUrl,
                        apiKey = effectiveKey
                    )
                }
            }
        },
    )
}
