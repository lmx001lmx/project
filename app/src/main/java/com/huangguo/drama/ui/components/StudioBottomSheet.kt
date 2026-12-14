package com.huangguo.drama.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioBottomSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = HuangguoColors.SurfaceCard,
        contentColor = HuangguoColors.TextPrimary,
        content = content
    )
}
