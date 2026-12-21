package com.huangguo.drama.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.huangguo.drama.ui.theme.HuangguoColors

/** Window constraints handle rotation, folding and multi-window without a device whitelist. */
@Composable
fun StudioColumns(
    modifier: Modifier = Modifier,
    rail: @Composable () -> Unit,
    content: @Composable (wide: Boolean) -> Unit
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val wide = maxWidth >= 760.dp
        val railWidth = (maxWidth * .36f).coerceIn(256.dp, 390.dp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (wide) Box(Modifier.width(railWidth).background(HuangguoColors.InsetSurface)) { rail() }
            Box(Modifier.weight(1f)) { content(wide) }
        }
    }
}
