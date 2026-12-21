package com.huangguo.drama.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioBottomSheet(onDismiss: () -> Unit, expandedWidth: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetMaxWidth = if (expandedWidth) androidx.compose.ui.unit.Dp.Unspecified else androidx.compose.material3.BottomSheetDefaults.SheetMaxWidth,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = HuangguoColors.SurfaceCard,
        contentColor = HuangguoColors.TextPrimary,
        content = content
    )
}
