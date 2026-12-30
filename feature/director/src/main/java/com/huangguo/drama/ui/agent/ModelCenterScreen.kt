package com.huangguo.drama.ui.agent

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderCatalog
import com.huangguo.drama.agent.AgentProviderPreset
import com.huangguo.drama.agent.supportsSlot
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.components.DirectorDisclosureCard
import com.huangguo.drama.ui.components.StudioTierHeader
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch

private val directorPresets = AgentProviderCatalog.PRESETS.filter {
    AgentProviderCatalog.buildTemplateProfileFromPreset(it).supportsSlot(AgentModelSlot.DIRECTOR)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelCenterScreen(
    registry: AgentModelRegistryState,
    aliases: Set<String>,
    onSetup: suspend (AgentProviderPreset, String, Boolean) -> Unit,
    onDirector: () -> Unit,
    onRoles: () -> Unit,
    onWorkbench: () -> Unit
) {
    val director = registry.profileFor(AgentModelSlot.DIRECTOR)
    val ready = director?.credentialsReady(aliases) == true
    val scriptReady = registry.profileFor(AgentModelSlot.SCRIPT)?.credentialsReady(aliases) == true
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var editing by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf("") }
    val preset = directorPresets.firstOrNull { it.id == selected }
    val canShare = remember(preset) { preset != null &&
        AgentProviderCatalog.buildTemplateProfileFromPreset(preset).supportsSlot(AgentModelSlot.SCRIPT) }
    var share by rememberSaveable(selected, scriptReady) { mutableStateOf(!scriptReady) }
    // Never persist an API key in saved instance state or carry it to another provider.
    var key by remember(selected) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var failed by remember(selected) { mutableStateOf(false) }
    val coreSlots = remember { AgentModelSlot.entries.filterNot { it == AgentModelSlot.IMAGE_FALLBACK } }
    val count = coreSlots.count { registry.profileFor(it)?.credentialsReady(aliases) == true }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("模型与密钥", style = MaterialTheme.typography.headlineMedium)
        Card(colors = CardDefaults.cardColors(containerColor = HuangguoColors.SurfaceCard)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ready && !editing) {
                    StudioTierHeader("总导演已配置", director?.name, "已保存")
                    Text("密钥保存在本机。可在服务商列表中检测连接。", style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = onDirector, modifier = Modifier.fillMaxWidth()) { Text("回到总导演") }
                    TextButton(onClick = { editing = true }) { Text("使用其他服务商或密钥") }
                } else {
                    StudioTierHeader("快速配置总导演", "只需一个密钥即可开始对话。编剧、绘图和视觉质检可单独配置。")
                    Text("1  选择服务商", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        directorPresets.forEach { item ->
                            FilterChip(selected = preset == item, enabled = !saving,
                                onClick = { selected = item.id }, label = { Text(item.shortLabel) })
                        }
                    }
                    if (preset != null) {
                        Text("${preset.recommendedModel}\n${preset.defaultBaseUrl}", style = MaterialTheme.typography.bodyMedium)
                        Text("2  输入密钥", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(value = key, onValueChange = { key = it.trim(); failed = false },
                            label = { Text("${preset.shortLabel} API Key") }, singleLine = true, enabled = !saving,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        if (canShare) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(share, enabled = !saving, role = Role.Checkbox) { share = it },
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = share, onCheckedChange = null)
                                Text(if (scriptReady) "同时更换当前编剧模型" else "编剧也使用此模型", Modifier.padding(start = 8.dp))
                            }
                        } else {
                            Text("编剧需单独选择兼容模型，可在下方设置。", style = MaterialTheme.typography.bodyMedium)
                        }
                        Text("保存会新增连接并切换所选分工，原连接保留。保存时不发起模型请求。",
                            style = MaterialTheme.typography.bodyMedium)
                        if (failed) Text("未完成保存，请检查密钥格式和本机存储后重试。", color = HuangguoColors.ErrorInk)
                        Button(modifier = Modifier.fillMaxWidth(), enabled = !saving && key.isNotBlank(), onClick = {
                            if (saving) return@Button
                            saving = true
                            focus.clearFocus()
                            scope.launch {
                                try {
                                    runCatchingCancellable { onSetup(preset, key, canShare && share) }
                                        .onSuccess { key = ""; editing = false; selected = "" }
                                        .onFailure { failed = true }
                                } finally { saving = false }
                            }
                        }) { Text(if (saving) "正在保存…" else "3  保存并启用总导演") }
                    }
                    if (ready) TextButton(enabled = !saving, onClick = { editing = false; selected = "" }) { Text("取消更换") }
                }
            }
        }
        WarmPaperSettingRow("导演与模型分工", "管理服务商、自定义地址、密钥和连接检测。",
            "已配置 $count / ${coreSlots.size} 项 · 编剧${if (scriptReady) "已配置" else "待配置"}", onRoles)
        DirectorDisclosureCard("诊断、图床与备份", "连通性体检、后台保活、图床配置、费用日志与 .hgcfg 配置备份") {
            Text("AI 对话与工作台统一使用上方模型中心配置。角色、场景等资源按项目实时同步。",
                style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onWorkbench, modifier = Modifier.fillMaxWidth()) { Text("打开诊断、图床与备份") }
        }
    }
}
