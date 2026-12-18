package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SceneAssetCard(
    sc: SceneAsset,
    busyAssetActions: Set<String>,
    isCopyingRefImage: Boolean,
    onGenerateSceneConceptArt: (String) -> Unit,
    onPickRefImage: (String) -> Unit,
    onDeriveSceneVariant: (sceneId: String, variantLabel: String) -> Unit,
    onSaveSceneToGlobalLibrary: ((String) -> Unit)?,
    onDeleteScene: (String) -> Unit,
    onEditScene: (SceneAsset) -> Unit
) {
    val sceneImageModel = resolveImageModel(sc.localImagePath.ifBlank { sc.referenceImageUrl })
    val sceneArtBusy = "scene_art:${sc.id}" in busyAssetActions
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        if (sceneImageModel != null) {
            AsyncImage(
                model = sceneImageModel,
                contentDescription = "${sc.name}概念图",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(72.dp)
                    .height(54.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            )
            Spacer(modifier = Modifier.width(10.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(sc.name, color = HuangguoColors.MangoGold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text("环境：${sc.environmentPrompt}", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            Text("布光：${sc.lightingStyle}", color = HuangguoColors.TextMuted, fontSize = 11.sp)
            FlowRow(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChipButton(
                    label = "编辑场景",
                    selected = false,
                    enabled = !sceneArtBusy && "scene_ref_img:${sc.id}" !in busyAssetActions && "derive_scene:${sc.id}" !in busyAssetActions
                ) { onEditScene(sc) }
                ChipButton(
                    label = if (sceneArtBusy) "生成概念图中..." else "一键概念图",
                    selected = sceneImageModel != null,
                    enabled = !sceneArtBusy
                ) { onGenerateSceneConceptArt(sc.id) }
                val sceneRefImgBusy = "scene_ref_img:${sc.id}" in busyAssetActions
                ChipButton(
                    label = if (sceneRefImgBusy) "导入参考图中..." else "相册导入参考图",
                    selected = false,
                    enabled = !sceneRefImgBusy && !isCopyingRefImage
                ) {
                    onPickRefImage(sc.id)
                }
                val deriveBusy = "derive_scene:${sc.id}" in busyAssetActions
                ChipButton(
                    label = if (deriveBusy) "衍生中..." else "衍生夜景",
                    selected = false,
                    enabled = !deriveBusy
                ) {
                    onDeriveSceneVariant(sc.id, "夜景")
                }
                ChipButton(
                    label = if (deriveBusy) "衍生中..." else "衍生雨夜",
                    selected = false,
                    enabled = !deriveBusy
                ) {
                    onDeriveSceneVariant(sc.id, "雨夜")
                }
                if (onSaveSceneToGlobalLibrary != null) {
                    ChipButton(
                        label = "存入全局库",
                        selected = false,
                        enabled = true
                    ) {
                        onSaveSceneToGlobalLibrary(sc.id)
                    }
                }
            }
        }
        StudioDeleteButton(sc.id, "场景", sc.name, onDeleteScene)
    }
}
