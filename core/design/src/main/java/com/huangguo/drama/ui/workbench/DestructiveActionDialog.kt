package com.huangguo.drama.ui.workbench

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
fun DestructiveActionDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    confirmLabel: String = "确认删除",
    dismissLabel: String = "取消"
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text(title, color = HuangguoColors.TextPrimary) },
        text = { Text(message, color = HuangguoColors.TextSecondary) },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel, color = HuangguoColors.TextSecondary) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmLabel, color = HuangguoColors.CrimsonHot) }
        }
    )
}
