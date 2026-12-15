package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun hubFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)

@Composable
internal fun AdvancedConnectionParamsSection(
    summaryHint: String = "",
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = "高级连接参数",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (!expanded && summaryHint.isNotBlank()) {
                    Text(
                        text = summaryHint,
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = if (expanded) "收起" else "展开",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content
            )
        }
    }
}

/** Keep credentials in memory only. Always check ownership again when taking a save/probe snapshot. */
class ConnectionCredential(url: String, initial: String, provider: Any? = null) {
    private var owner by mutableStateOf(provider to url.trim())
    private var secret by mutableStateOf(initial)

    fun moveTo(url: String, provider: Any? = null) {
        val next = provider to url.trim()
        if (owner != next) {
            owner = next
            secret = ""
        }
    }

    fun edit(url: String, value: String, provider: Any? = null) {
        if (owner == (provider to url.trim())) secret = value
    }

    fun forConnection(url: String, provider: Any? = null): String =
        if (owner == (provider to url.trim())) secret else ""
}

@Composable
internal fun <T> DraftProbe(label: String, draft: T, probe: (suspend (T) -> Result<String>)?) {
    // Disposing this group cancels a stale request and discards its local result.
    key(draft) {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }
        if (message.isNotEmpty()) Text(message, color = HuangguoColors.TextPrimary, fontSize = 12.sp)
        ConnectivityProbeButton(
            idleLabel = "测试${label}连通性",
            probingLabel = "${label}连通性测试中...",
            isProbing = busy,
            onClick = {
                if (probe == null) {
                    message = "当前环境暂未接入${label}连通性探测服务"
                } else if (!busy) {
                    busy = true
                    message = ""
                    scope.launch {
                        try {
                            val result = probe(draft).getOrThrow()
                            message = "${label}连通性正常：$result"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            message = "${label}连通性失败：${e.message ?: "请检查配置"}"
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        )
    }
}

@Composable
internal fun ConnectivityProbeButton(
    idleLabel: String,
    probingLabel: String,
    isProbing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isProbing) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
            .border(
                1.dp,
                if (isProbing) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                RoundedCornerShape(12.dp)
            )
            .clickable(enabled = !isProbing, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (isProbing) probingLabel else idleLabel,
            color = if (isProbing) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
