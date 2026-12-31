package com.huangguo.drama.ui.models

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.domain.model.ComfyUiConditionSource
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.ComfyUiLoraEntry
import com.huangguo.drama.domain.model.ComfyUiRegionalMode
import com.huangguo.drama.domain.model.ComfyUiSeedMode
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_WORKFLOW_JSON_BYTES = 2 * 1024 * 1024

private class FloatConfigDraft(initialValue: Float) {
    var text by mutableStateOf(initialValue.toString())
        private set
    private var lastConfigValue = initialValue

    fun updateFromConfig(value: Float) {
        if (value != lastConfigValue) {
            lastConfigValue = value
            text = value.toString()
        }
    }

    fun updateFromUser(raw: String, min: Float, max: Float, onValue: (Float) -> Unit) {
        text = raw
        raw.toFloatOrNull()?.takeIf { it.isFinite() }?.let { parsed ->
            val clamped = parsed.coerceIn(min, max)
            lastConfigValue = clamped
            onValue(clamped)
        }
    }
}

@Composable
private fun rememberFloatConfigDraft(
    draftMemory: ModelHubDraftMemory,
    key: String,
    value: Float,
    resetKey: Any? = Unit
): FloatConfigDraft {
    val draft = draftMemory.state(key, resetKey) { FloatConfigDraft(value) }.value
    LaunchedEffect(key, value) { draft.updateFromConfig(value) }
    return draft
}

@Composable
internal fun ComfyUiConfigSection(
    draftMemory: ModelHubDraftMemory,
    config: ComfyUiConfig,
    onChange: (ComfyUiConfig) -> Unit,
    onNotice: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showWorkflowEditor by draftMemory.state("comfy.showWorkflowEditor", null) { false }

    val workflowInspection = remember(config.workflowJson) {
        if (config.workflowJson.isBlank()) null else ComfyUiWorkflowBuilder.inspectWorkflow(config.workflowJson)
    }

    val latestConfig by androidx.compose.runtime.rememberUpdatedState(config)
    val latestOnChange by androidx.compose.runtime.rememberUpdatedState(onChange)
    val latestOnNotice by androidx.compose.runtime.rememberUpdatedState(onNotice)

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                com.huangguo.drama.runCatchingCancellable {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            require(total <= MAX_WORKFLOW_JSON_BYTES) { "工作流文件过大（上限 2MB）" }
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    } ?: error("无法读取所选工作流文件")
                    val raw = bytes.toString(Charsets.UTF_8)
                    val summary = ComfyUiWorkflowBuilder.inspectWorkflow(raw).getOrThrow()
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty().ifBlank { "导入工作流.json" }
                    Triple(raw, name, summary)
                }
            }
            imported.onSuccess { (raw, fileName, summary) ->
                latestOnChange(latestConfig.copy(workflowJson = raw, workflowName = fileName))
                latestOnNotice("工作流已导入：${summary.describe()}")
            }.onFailure { err ->
                latestOnNotice("工作流导入失败：${err.message ?: "请检查 API 格式 JSON"}")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "ComfyUI 工作流与可控生图",
            color = HuangguoColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "支持导入 API 格式工作流 JSON、角色/画风 LoRA 权重、种子锁定、ControlNet、IP-Adapter 与高清修复。直传本地参考图，无需配置图床。",
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp
        )

        // 工作流 JSON 模板导入与状态
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                modifier = Modifier.weight(1f)
            ) {
                Text("导入工作流 JSON", fontSize = 11.5.sp)
            }
            OutlinedButton(
                onClick = { showWorkflowEditor = true }
            ) {
                Text(if (config.workflowJson.isBlank()) "粘贴 JSON" else "编辑 JSON", fontSize = 11.5.sp)
            }
            if (config.workflowJson.isNotBlank()) {
                TextButton(onClick = { onChange(config.copy(workflowJson = "", workflowName = "")) }) {
                    Text("清空", color = HuangguoColors.ErrorInk, fontSize = 11.5.sp)
                }
            }
        }
        val workflowStatusColor = when {
            workflowInspection == null -> HuangguoColors.TextSecondary
            workflowInspection.isSuccess -> HuangguoColors.EmeraldDone
            else -> HuangguoColors.ErrorInk
        }
        val workflowStatusText = when {
            workflowInspection == null -> "当前使用：内置 SDXL 7 节点默认工作流（支持占位符模板覆盖）"
            workflowInspection.isSuccess -> "模板「${config.workflowName.ifBlank { "自定义工作流" }}」：${workflowInspection.getOrNull()?.describe().orEmpty()}"
            else -> "模板校验失败：${workflowInspection.exceptionOrNull()?.message.orEmpty()}"
        }
        Text(text = workflowStatusText, color = workflowStatusColor, fontSize = 11.sp)

        // 种子策略与基础采样参数
        Text("种子策略", color = HuangguoColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ComfyUiSeedMode.entries.forEach { mode ->
                val selected = config.seedMode == mode
                Text(
                    text = mode.label,
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .clickable { onChange(config.copy(seedMode = mode)) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            var stepsText by draftMemory.state("comfy.steps", config.steps) { config.steps.toString() }
            val cfgText = rememberFloatConfigDraft(draftMemory, "comfy.cfg", config.cfg)
            var refBudgetText by draftMemory.state("comfy.referenceBudget", config.referenceBudget) {
                config.referenceBudget.toString()
            }
            OutlinedTextField(
                value = stepsText,
                onValueChange = { raw ->
                    stepsText = raw.filter { it.isDigit() }
                    stepsText.toIntOrNull()?.let { onChange(config.copy(steps = it.coerceIn(1, 150))) }
                },
                label = { Text("步数") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = hubFieldColors(),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = cfgText.text,
                onValueChange = { raw ->
                    cfgText.updateFromUser(raw, 1f, 30f) { onChange(config.copy(cfg = it)) }
                },
                label = { Text("CFG") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = hubFieldColors(),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = refBudgetText,
                onValueChange = { raw ->
                    refBudgetText = raw.filter { it.isDigit() }
                    refBudgetText.toIntOrNull()?.let { onChange(config.copy(referenceBudget = it.coerceIn(0, 8))) }
                },
                label = { Text("参考上限") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = hubFieldColors(),
                modifier = Modifier.weight(1f)
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = config.samplerName,
                onValueChange = { onChange(config.copy(samplerName = it)) },
                label = { Text("采样器") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = config.scheduler,
                onValueChange = { onChange(config.copy(scheduler = it)) },
                label = { Text("调度器") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.weight(1f)
            )
        }

        // LoRA 权重配置
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "角色 / 画风 LoRA（${config.loras.count { it.enabled && it.name.isNotBlank() }}/${config.loras.size} 启用）",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = {
                onChange(config.copy(loras = config.loras + ComfyUiLoraEntry(name = "")))
            }) {
                Text("+ 添加 LoRA", fontSize = 11.5.sp)
            }
        }
        config.loras.forEachIndexed { index, lora ->
            fun updateLora(next: ComfyUiLoraEntry) {
                onChange(config.copy(loras = config.loras.mapIndexed { i, item -> if (i == index) next else item }))
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = lora.enabled,
                        onCheckedChange = { updateLora(lora.copy(enabled = it)) }
                    )
                    OutlinedTextField(
                        value = lora.name,
                        onValueChange = { updateLora(lora.copy(name = it)) },
                        label = { Text("LoRA 文件名（如 style.safetensors）") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f).padding(start = 6.dp)
                    )
                    TextButton(onClick = {
                        onChange(config.copy(loras = config.loras.filterIndexed { i, _ -> i != index }))
                    }) {
                        Text("删", color = HuangguoColors.ErrorInk, fontSize = 11.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val mwText = rememberFloatConfigDraft(
                        draftMemory, "comfy.lora.$index.modelWeight", lora.modelWeight, config.loras.size
                    )
                    val cwText = rememberFloatConfigDraft(
                        draftMemory, "comfy.lora.$index.clipWeight", lora.clipWeight, config.loras.size
                    )
                    OutlinedTextField(
                        value = mwText.text,
                        onValueChange = { raw ->
                            mwText.updateFromUser(raw, -2f, 2f) {
                                updateLora(lora.copy(modelWeight = it))
                            }
                        },
                        label = { Text("Model权重") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = cwText.text,
                        onValueChange = { raw ->
                            cwText.updateFromUser(raw, -2f, 2f) {
                                updateLora(lora.copy(clipWeight = it))
                            }
                        },
                        label = { Text("CLIP权重") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = lora.characterName,
                        onValueChange = { updateLora(lora.copy(characterName = it)) },
                        label = { Text("角色(空=全局)") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1.2f)
                    )
                }
            }
        }

        // ControlNet（可选）
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("启用 ControlNet（可选）", modifier = Modifier.weight(1f), color = HuangguoColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Switch(
                checked = config.controlNet.enabled,
                onCheckedChange = { onChange(config.copy(controlNet = config.controlNet.copy(enabled = it))) }
            )
        }
        if (config.controlNet.enabled) {
            val strengthText = rememberFloatConfigDraft(draftMemory, "comfy.controlNet.strength", config.controlNet.strength)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = config.controlNet.modelName,
                    onValueChange = { onChange(config.copy(controlNet = config.controlNet.copy(modelName = it))) },
                    label = { Text("ControlNet 模型名") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(2f)
                )
                OutlinedTextField(
                    value = strengthText.text,
                    onValueChange = { raw ->
                        strengthText.updateFromUser(raw, 0f, 2f) {
                            onChange(config.copy(controlNet = config.controlNet.copy(strength = it)))
                        }
                    },
                    label = { Text("强度") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ComfyUiConditionSource.entries.forEach { src ->
                    val active = config.controlNet.source == src
                    Text(
                        text = src.label,
                        color = if (active) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable { onChange(config.copy(controlNet = config.controlNet.copy(source = src))) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            Text("预处理节点（可选，需 ComfyUI 安装对应预处理器）", color = HuangguoColors.TextMuted, fontSize = 10.5.sp)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ComfyUiControlNetPreprocessor.entries.forEach { preproc ->
                    val active = config.controlNet.preprocessor == preproc
                    Text(
                        text = preproc.label,
                        color = if (active) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable { onChange(config.copy(controlNet = config.controlNet.copy(preprocessor = preproc))) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // IP-Adapter（可选）
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("启用 IP-Adapter 多参考注入（可选）", modifier = Modifier.weight(1f), color = HuangguoColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Switch(
                checked = config.ipAdapter.enabled,
                onCheckedChange = { onChange(config.copy(ipAdapter = config.ipAdapter.copy(enabled = it))) }
            )
        }
        if (config.ipAdapter.enabled) {
            val ipWeightText = rememberFloatConfigDraft(draftMemory, "comfy.ipAdapter.weight", config.ipAdapter.weight)
            var ipMaxText by draftMemory.state("comfy.ipAdapter.maxImages", config.ipAdapter.maxImages) {
                config.ipAdapter.maxImages.toString()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!config.ipAdapter.splitStyleAndIdentity) {
                    OutlinedTextField(
                        value = ipWeightText.text,
                        onValueChange = { raw ->
                            ipWeightText.updateFromUser(raw, 0f, 2f) {
                                onChange(config.copy(ipAdapter = config.ipAdapter.copy(weight = it)))
                            }
                        },
                        label = { Text("权重") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = ipMaxText,
                    onValueChange = { raw ->
                        ipMaxText = raw.filter { it.isDigit() }
                        ipMaxText.toIntOrNull()?.let {
                            onChange(config.copy(ipAdapter = config.ipAdapter.copy(maxImages = it.coerceIn(1, 8))))
                        }
                    },
                    label = { Text("最多图数") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = config.ipAdapter.preset,
                    onValueChange = { onChange(config.copy(ipAdapter = config.ipAdapter.copy(preset = it))) },
                    label = { Text("Preset") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(1.8f)
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("风格与身份分离双路注入", modifier = Modifier.weight(1f), color = HuangguoColors.TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                Switch(
                    checked = config.ipAdapter.splitStyleAndIdentity,
                    onCheckedChange = { onChange(config.copy(ipAdapter = config.ipAdapter.copy(splitStyleAndIdentity = it))) }
                )
            }
            if (config.ipAdapter.splitStyleAndIdentity) {
                val styleWText = rememberFloatConfigDraft(draftMemory, "comfy.ipAdapter.styleWeight", config.ipAdapter.styleWeight)
                val styleStartText = rememberFloatConfigDraft(draftMemory, "comfy.ipAdapter.styleStartAt", config.ipAdapter.styleStartAt)
                val styleEndText = rememberFloatConfigDraft(draftMemory, "comfy.ipAdapter.styleEndAt", config.ipAdapter.styleEndAt)
                val idWText = rememberFloatConfigDraft(draftMemory, "comfy.ipAdapter.identityWeight", config.ipAdapter.identityWeight)
                val idStartText = rememberFloatConfigDraft(draftMemory, "comfy.ipAdapter.identityStartAt", config.ipAdapter.identityStartAt)
                val idEndText = rememberFloatConfigDraft(draftMemory, "comfy.ipAdapter.identityEndAt", config.ipAdapter.identityEndAt)
                val weightTypes = remember { listOf("style transfer", "strong style transfer", "linear", "ease in-out", "composition") }
                val combineModes = remember { listOf("concat", "add", "subtract", "average", "norm average") }
                val scalingModes = remember { listOf("V only", "K+V", "K+V w/ C penalty", "K+mean(V) w/ C penalty") }

                Text("画风支路（STYLE）", color = HuangguoColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = styleWText.text,
                        onValueChange = { raw ->
                            styleWText.updateFromUser(raw, 0f, 2f) {
                                onChange(config.copy(ipAdapter = config.ipAdapter.copy(styleWeight = it)))
                            }
                        },
                        label = { Text("权重") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = styleStartText.text,
                        onValueChange = { raw ->
                            styleStartText.updateFromUser(raw, 0f, 1f) { nextStart ->
                                onChange(config.copy(ipAdapter = config.ipAdapter.copy(styleStartAt = nextStart, styleEndAt = maxOf(config.ipAdapter.styleEndAt, nextStart))))
                            }
                        },
                        label = { Text("起始") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = styleEndText.text,
                        onValueChange = { raw ->
                            styleEndText.updateFromUser(raw, 0f, 1f) { nextEnd ->
                                onChange(config.copy(ipAdapter = config.ipAdapter.copy(styleEndAt = nextEnd, styleStartAt = minOf(config.ipAdapter.styleStartAt, nextEnd))))
                            }
                        },
                        label = { Text("结束") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    weightTypes.forEach { mode ->
                        val active = config.ipAdapter.styleWeightType == mode
                        Text(
                            text = mode,
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable { onChange(config.copy(ipAdapter = config.ipAdapter.copy(styleWeightType = mode))) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Text("角色/场景/衔接支路（IDENTITY）", color = HuangguoColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = idWText.text,
                        onValueChange = { raw ->
                            idWText.updateFromUser(raw, 0f, 2f) {
                                onChange(config.copy(ipAdapter = config.ipAdapter.copy(identityWeight = it)))
                            }
                        },
                        label = { Text("权重") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = idStartText.text,
                        onValueChange = { raw ->
                            idStartText.updateFromUser(raw, 0f, 1f) { nextStart ->
                                onChange(config.copy(ipAdapter = config.ipAdapter.copy(identityStartAt = nextStart, identityEndAt = maxOf(config.ipAdapter.identityEndAt, nextStart))))
                            }
                        },
                        label = { Text("起始") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = idEndText.text,
                        onValueChange = { raw ->
                            idEndText.updateFromUser(raw, 0f, 1f) { nextEnd ->
                                onChange(config.copy(ipAdapter = config.ipAdapter.copy(identityEndAt = nextEnd, identityStartAt = minOf(config.ipAdapter.identityStartAt, nextEnd))))
                            }
                        },
                        label = { Text("结束") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    weightTypes.forEach { mode ->
                        val active = config.ipAdapter.identityWeightType == mode
                        Text(
                            text = mode,
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable { onChange(config.copy(ipAdapter = config.ipAdapter.copy(identityWeightType = mode))) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Text("Embedding 合并 / 缩放", color = HuangguoColors.TextMuted, fontSize = 10.5.sp)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    combineModes.forEach { mode ->
                        val active = config.ipAdapter.combineEmbeds == mode
                        Text(
                            text = mode,
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable { onChange(config.copy(ipAdapter = config.ipAdapter.copy(combineEmbeds = mode))) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    scalingModes.forEach { mode ->
                        val active = config.ipAdapter.embedsScaling == mode
                        Text(
                            text = mode,
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable { onChange(config.copy(ipAdapter = config.ipAdapter.copy(embedsScaling = mode))) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // Hires Fix（可选）
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("启用高清修复 Hires Fix（可选）", modifier = Modifier.weight(1f), color = HuangguoColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Switch(
                checked = config.hiresFix.enabled,
                onCheckedChange = { onChange(config.copy(hiresFix = config.hiresFix.copy(enabled = it))) }
            )
        }
        if (config.hiresFix.enabled) {
            val scaleText = rememberFloatConfigDraft(draftMemory, "comfy.hiresFix.scale", config.hiresFix.scale)
            var hiresStepsText by draftMemory.state("comfy.hiresFix.steps", config.hiresFix.steps) {
                config.hiresFix.steps.toString()
            }
            val denoiseText = rememberFloatConfigDraft(draftMemory, "comfy.hiresFix.denoise", config.hiresFix.denoise)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = scaleText.text,
                    onValueChange = { raw ->
                        scaleText.updateFromUser(raw, 1.1f, 3.0f) {
                            onChange(config.copy(hiresFix = config.hiresFix.copy(scale = it)))
                        }
                    },
                    label = { Text("倍率") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = hiresStepsText,
                    onValueChange = { raw ->
                        hiresStepsText = raw.filter { it.isDigit() }
                        hiresStepsText.toIntOrNull()?.let {
                            onChange(config.copy(hiresFix = config.hiresFix.copy(steps = it.coerceIn(1, 80))))
                        }
                    },
                    label = { Text("二采步数") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = denoiseText.text,
                    onValueChange = { raw ->
                        denoiseText.updateFromUser(raw, 0.1f, 0.9f) {
                            onChange(config.copy(hiresFix = config.hiresFix.copy(denoise = it)))
                        }
                    },
                    label = { Text("重绘幅度") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = config.hiresFix.upscalerModel,
                onValueChange = { onChange(config.copy(hiresFix = config.hiresFix.copy(upscalerModel = it))) },
                label = { Text("放大器（Latent (bicubic) 或如 4x-AnimeSharp.pth）") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            if (config.hiresFix.upscalerModel.isBlank() || config.hiresFix.upscalerModel.startsWith("Latent", ignoreCase = true)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("bicubic", "bilinear", "area", "bislerp", "nearest-exact").forEach { method ->
                        val active = config.hiresFix.latentUpscaleMethod.equals(method, ignoreCase = true)
                        Text(
                            text = method,
                            color = if (active) HuangguoColors.TextPrimary else HuangguoColors.TextSecondary,
                            fontSize = 10.5.sp,
                            modifier = Modifier
                                .background(
                                    if (active) HuangguoColors.MangoGold.copy(alpha = 0.25f) else HuangguoColors.SurfaceElevated,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { onChange(config.copy(hiresFix = config.hiresFix.copy(latentUpscaleMethod = method))) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // ControlNet #2（多路叠加，如 Depth + Lineart）
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("启用第二路 ControlNet（Depth / Lineart 叠加）", modifier = Modifier.weight(1f), color = HuangguoColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Switch(
                checked = config.secondaryControlNet.enabled,
                onCheckedChange = { onChange(config.copy(secondaryControlNet = config.secondaryControlNet.copy(enabled = it))) }
            )
        }
        if (config.secondaryControlNet.enabled) {
            val secCnStrength = rememberFloatConfigDraft(draftMemory, "comfy.cn2.strength", config.secondaryControlNet.strength)
            OutlinedTextField(
                value = config.secondaryControlNet.modelName,
                onValueChange = { onChange(config.copy(secondaryControlNet = config.secondaryControlNet.copy(modelName = it))) },
                label = { Text("第二路模型文件名（如 controlnet-depth-sdxl.safetensors）") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ComfyUiControlNetPreprocessor.entries.forEach { prep ->
                    val active = config.secondaryControlNet.preprocessor == prep
                    Text(
                        text = prep.label,
                        color = if (active) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable { onChange(config.copy(secondaryControlNet = config.secondaryControlNet.copy(preprocessor = prep))) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            OutlinedTextField(
                value = secCnStrength.text,
                onValueChange = { raw ->
                    secCnStrength.updateFromUser(raw, 0f, 2f) {
                        onChange(config.copy(secondaryControlNet = config.secondaryControlNet.copy(strength = it)))
                    }
                },
                label = { Text("第二路控制强度") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 双人分域提示词 & 独立 IP-Adapter Mask
        Text("双人分域提示词 / 独立 Mask（防串脸）", color = HuangguoColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ComfyUiRegionalMode.entries.forEach { mode ->
                val active = config.regional.mode == mode
                Text(
                    text = mode.label,
                    color = if (active) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .clickable { onChange(config.copy(regional = config.regional.copy(mode = mode))) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        if (config.regional.mode != ComfyUiRegionalMode.OFF) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("为双人参考图绑定独立 attn_mask", modifier = Modifier.weight(1f), color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
                Switch(
                    checked = config.regional.bindPerCharacterIpAdapter,
                    onCheckedChange = { onChange(config.copy(regional = config.regional.copy(bindPerCharacterIpAdapter = it))) }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("分域模式", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                listOf("default" to "柔边融合", "mask bounds" to "硬边界").forEach { (areaVal, label) ->
                    val active = config.regional.setCondArea == areaVal
                    Text(
                        text = label,
                        color = if (active) HuangguoColors.TextPrimary else HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        modifier = Modifier
                            .background(
                                if (active) HuangguoColors.MangoGold.copy(alpha = 0.25f) else HuangguoColors.SurfaceElevated,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable { onChange(config.copy(regional = config.regional.copy(setCondArea = areaVal))) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // CLIP Skip (CLIPSetLastLayer)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("CLIP Skip", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
            listOf(0 to "自动(-2)", 1 to "关闭", 2 to "-2", 3 to "-3").forEach { (value, label) ->
                val active = config.clipSkip == value
                Text(
                    text = label,
                    color = if (active) HuangguoColors.TextPrimary else HuangguoColors.TextSecondary,
                    fontSize = 10.5.sp,
                    modifier = Modifier
                        .background(
                            if (active) HuangguoColors.MangoGold.copy(alpha = 0.25f) else HuangguoColors.SurfaceElevated,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onChange(config.copy(clipSkip = value)) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        // 分辨率对齐粒度（SDXL/Pony 建议 64px，Flux 建议 16px）
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("尺寸对齐", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
            listOf(8 to "8px(兼容)", 16 to "16px(Flux)", 64 to "64px(SDXL/Pony)").forEach { (value, label) ->
                val active = config.dimensionAlignment == value
                Text(
                    text = label,
                    color = if (active) HuangguoColors.TextPrimary else HuangguoColors.TextSecondary,
                    fontSize = 10.5.sp,
                    modifier = Modifier
                        .background(
                            if (active) HuangguoColors.MangoGold.copy(alpha = 0.25f) else HuangguoColors.SurfaceElevated,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onChange(config.copy(dimensionAlignment = value)) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // Impact Pack FaceDetailer / HandDetailer 自动检测精修
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("半褪场景注入圣光/柔光遮挡词（15+）", modifier = Modifier.weight(1f), color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
            Switch(
                checked = config.includeLightCensoringTags,
                onCheckedChange = { onChange(config.copy(includeLightCensoringTags = it)) }
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("启用自动检测精修 Face / HandDetailer", modifier = Modifier.weight(1f), color = HuangguoColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Switch(
                checked = config.detailer.enabled,
                onCheckedChange = { onChange(config.copy(detailer = config.detailer.copy(enabled = it))) }
            )
        }
        if (config.detailer.enabled) {
            val faceDenoiseText = rememberFloatConfigDraft(draftMemory, "comfy.det.faceDenoise", config.detailer.faceDenoise)
            val handDenoiseText = rememberFloatConfigDraft(draftMemory, "comfy.det.handDenoise", config.detailer.handDenoise)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("修脸/眼神（FaceDetailer）", modifier = Modifier.weight(1f), color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
                Switch(
                    checked = config.detailer.faceEnabled,
                    onCheckedChange = { onChange(config.copy(detailer = config.detailer.copy(faceEnabled = it))) }
                )
            }
            if (config.detailer.faceEnabled) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = config.detailer.faceDetectorModel,
                        onValueChange = { onChange(config.copy(detailer = config.detailer.copy(faceDetectorModel = it))) },
                        label = { Text("脸部检测模型") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = faceDenoiseText.text,
                        onValueChange = { raw ->
                            faceDenoiseText.updateFromUser(raw, 0.1f, 0.8f) {
                                onChange(config.copy(detailer = config.detailer.copy(faceDenoise = it)))
                            }
                        },
                        label = { Text("重绘") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("修手/指节（HandDetailer）", modifier = Modifier.weight(1f), color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
                Switch(
                    checked = config.detailer.handEnabled,
                    onCheckedChange = { onChange(config.copy(detailer = config.detailer.copy(handEnabled = it))) }
                )
            }
            if (config.detailer.handEnabled) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = config.detailer.handDetectorModel,
                        onValueChange = { onChange(config.copy(detailer = config.detailer.copy(handDetectorModel = it))) },
                        label = { Text("手部检测模型") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = handDenoiseText.text,
                        onValueChange = { raw ->
                            handDenoiseText.updateFromUser(raw, 0.1f, 0.8f) {
                                onChange(config.copy(detailer = config.detailer.copy(handDenoise = it)))
                            }
                        },
                        label = { Text("重绘") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = hubFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (showWorkflowEditor) {
        var jsonDraft by draftMemory.state("comfy.workflowJson", config.workflowJson) { config.workflowJson }
        val checkResult = remember(jsonDraft) {
            if (jsonDraft.isBlank()) null else ComfyUiWorkflowBuilder.inspectWorkflow(jsonDraft)
        }
        AlertDialog(
            onDismissRequest = { showWorkflowEditor = false },
            containerColor = HuangguoColors.SurfaceCard,
            title = { Text("编辑 API 格式工作流 JSON", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "请使用 ComfyUI Dev Mode 的「Save (API Format)」导出内容，支持 {{positive_prompt}} / {{seed}} / {{width}} / {{height}} 等占位符。",
                        fontSize = 11.5.sp,
                        color = HuangguoColors.TextMuted
                    )
                    OutlinedTextField(
                        value = jsonDraft,
                        onValueChange = { jsonDraft = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp),
                        colors = hubFieldColors(),
                        isError = checkResult?.isFailure == true
                    )
                    if (checkResult != null) {
                        Text(
                            text = if (checkResult.isSuccess) {
                                "校验通过：${checkResult.getOrNull()?.describe().orEmpty()}"
                            } else {
                                "校验失败：${checkResult.exceptionOrNull()?.message.orEmpty()}"
                            },
                            fontSize = 11.sp,
                            color = if (checkResult.isSuccess) HuangguoColors.EmeraldDone else HuangguoColors.ErrorInk
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = jsonDraft.isBlank() || checkResult?.isSuccess == true,
                    onClick = {
                        onChange(
                            config.copy(
                                workflowJson = jsonDraft.trim(),
                                workflowName = if (jsonDraft.isBlank()) "" else config.workflowName.ifBlank { "自定义工作流" }
                            )
                        )
                        showWorkflowEditor = false
                    }
                ) { Text("应用模板") }
            },
            dismissButton = {
                TextButton(onClick = { showWorkflowEditor = false }) { Text("取消") }
            }
        )
    }
}
