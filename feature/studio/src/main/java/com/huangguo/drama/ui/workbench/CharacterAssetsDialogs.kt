package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
internal fun AddSceneDialog(
    projectId: String,
    onDismiss: () -> Unit,
    onSaveScene: (SceneAsset) -> Unit,
    initial: SceneAsset? = null
) {
    var sceneName by remember(projectId, initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var envPrompt by remember(projectId, initial?.id) { mutableStateOf(initial?.environmentPrompt.orEmpty()) }
    var lighting by remember(projectId, initial?.id) { mutableStateOf(initial?.lightingStyle ?: "霓虹冷青与暖金强对比") }
    var sceneRefUrl by remember(projectId, initial?.id) { mutableStateOf(initial?.referenceImageUrl.orEmpty()) }
    AlertDialog(
        onDismissRequest = { onDismiss() },
        containerColor = HuangguoColors.SurfaceDark,
        title = { Text(if (initial == null) "新建场景一致性卡片" else "编辑场景一致性卡片", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = sceneName, onValueChange = { sceneName = it }, label = { Text("场景名 (如：暴雨天穹大厦门口)") }, singleLine = true, colors = studioFieldColors())
                OutlinedTextField(value = envPrompt, onValueChange = { envPrompt = it }, label = { Text("环境与建筑细节描述") }, minLines = 2, colors = studioFieldColors())
                OutlinedTextField(value = lighting, onValueChange = { lighting = it }, label = { Text("固定布光与色调") }, singleLine = true, colors = studioFieldColors())
                OutlinedTextField(value = sceneRefUrl, onValueChange = { sceneRefUrl = it }, label = { Text("场景参考图 URL (选填)") }, singleLine = true, colors = studioFieldColors())
            }
        },
        confirmButton = {
            TextButton(enabled = sceneName.isNotBlank(), onClick = {
                val original = initial ?: SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = sceneName.trim(),
                    environmentPrompt = envPrompt.ifBlank { sceneName.trim() }
                )
                onSaveScene(original.copy(
                    name = sceneName.trim(),
                    environmentPrompt = envPrompt.ifBlank { sceneName.trim() },
                    lightingStyle = lighting.trim(),
                    referenceImageUrl = sceneRefUrl.trim()
                ))
                onDismiss()
            }) { Text("保存场景", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = { onDismiss() }) { Text("取消", color = HuangguoColors.TextSecondary) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddCharacterDialog(
    projectId: String,
    onDismiss: () -> Unit,
    onSaveCharacter: (CharacterAsset) -> Unit,
    initial: CharacterAsset? = null
) {
    var name by remember(projectId, initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var aliasesInput by remember(projectId, initial?.id) { mutableStateOf(initial?.aliases?.joinToString("、").orEmpty()) }
    var roleTag by remember(projectId, initial?.id) { mutableStateOf(initial?.roleTag ?: "主角") }
    var roleTier by remember(projectId, initial?.id) { mutableStateOf(initial?.roleTier ?: CharacterRoleTier.SUPPORTING) }
    var appearance by remember(projectId, initial?.id) { mutableStateOf(initial?.appearancePrompt.orEmpty()) }
    var wardrobe by remember(projectId, initial?.id) { mutableStateOf(initial?.wardrobePrompt.orEmpty()) }
    var refUrl by remember(projectId, initial?.id) { mutableStateOf(initial?.referenceImageUrl.orEmpty()) }

    AlertDialog(
        onDismissRequest = { onDismiss() },
        containerColor = HuangguoColors.SurfaceDark,
        title = { Text(if (initial == null) "新建角色一致性卡片" else "编辑角色一致性卡片", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("角色名") }, singleLine = true, colors = studioFieldColors())
                OutlinedTextField(value = aliasesInput, onValueChange = { aliasesInput = it }, label = { Text("别名/称谓 (用、或逗号分隔，选填)") }, singleLine = true, colors = studioFieldColors())
                OutlinedTextField(value = roleTag, onValueChange = { roleTag = it }, label = { Text("角色定位 (如：男主/反派)") }, singleLine = true, colors = studioFieldColors())
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CharacterRoleTier.entries.forEach { tier ->
                        ChipButton(
                            label = tier.label,
                            selected = roleTier == tier
                        ) { roleTier = tier }
                    }
                }
                OutlinedTextField(value = appearance, onValueChange = { appearance = it }, label = { Text("外貌特征锚点 (脸型/发型/气质)") }, minLines = 2, colors = studioFieldColors())
                OutlinedTextField(value = wardrobe, onValueChange = { wardrobe = it }, label = { Text("固定服饰描述") }, singleLine = true, colors = studioFieldColors())
                OutlinedTextField(value = refUrl, onValueChange = { refUrl = it }, label = { Text("角色参考图 URL (选填)") }, singleLine = true, colors = studioFieldColors())
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                val cleanName = name.trim()
                val parsedAliases = CharacterNameMatcher.parseAliasesInput(aliasesInput, cleanName)
                val original = initial ?: CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = cleanName,
                    roleTag = roleTag.trim(),
                    appearancePrompt = appearance.ifBlank { "高颜值东亚角色，轮廓清晰" },
                    wardrobePrompt = wardrobe.ifBlank { "精致现代服装" },
                    aliases = parsedAliases,
                    roleTier = roleTier
                )
                onSaveCharacter(original.copy(
                    name = cleanName,
                    roleTag = roleTag.trim(),
                    appearancePrompt = appearance.ifBlank { "高颜值东亚角色，轮廓清晰" },
                    wardrobePrompt = wardrobe.ifBlank { "精致现代服装" },
                    referenceImageUrl = refUrl.trim(),
                    aliases = parsedAliases,
                    roleTier = roleTier
                ))
                onDismiss()
            }) {
                Text("保存角色", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = { onDismiss() }) { Text("取消", color = HuangguoColors.TextSecondary) }
        }
    )
}

@Composable
internal fun TurnaroundPreviewDialog(
    target: CharacterAsset,
    explicitPath: String?,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onRegenerate: (String) -> Unit
) {
    val context = LocalContext.current
    var turnaroundModel by remember(
        target.id,
        explicitPath,
        target.referenceImageUrl
    ) { mutableStateOf<Any?>(null) }
    LaunchedEffect(
        target.id,
        explicitPath,
        target.referenceImageUrl
    ) {
        val filesDir = withContext(Dispatchers.IO) { context.filesDir }
        turnaroundModel = resolveTurnaroundImageModel(
            filesDir = filesDir,
            character = target,
            explicitPath = explicitPath
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceDark,
        title = {
            Text(
                text = "${target.name} · 四视图设定表",
                color = HuangguoColors.TextPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (turnaroundModel != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = turnaroundModel,
                            contentDescription = "${target.name}四视图设定表",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    Text(
                        text = "未找到本地四视图文件，可点击「重新生成」刷新设定表。",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Text(
                    text = "正面、四分之三侧、正侧面、背面。已有定妆图时不会自动替换角色参考。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isBusy,
                onClick = {
                    val charId = target.id
                    onRegenerate(charId)
                }
            ) {
                Text(
                    text = if (isBusy) "生成中..." else "重新生成",
                    color = HuangguoColors.MangoGold,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = HuangguoColors.TextSecondary)
            }
        }
    )
}
