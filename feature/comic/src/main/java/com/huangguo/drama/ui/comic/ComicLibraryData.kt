package com.huangguo.drama.ui.comic

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keep the displayed result tied to the project and content versions that requested it. */
@Composable
fun <T : Any> ComicLibraryData(
    vararg keys: Any?,
    onDismiss: () -> Unit,
    load: suspend () -> T,
    content: @Composable (T) -> Unit
) {
    var result by remember(*keys) { mutableStateOf<Result<T>?>(null) }
    var retry by remember(*keys) { mutableStateOf(0) }
    LaunchedEffect(*keys, retry) {
        result = null
        result = try {
            Result.success(withContext(Dispatchers.IO) { load() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    val loaded = result?.getOrNull()
    if (loaded != null) content(loaded) else AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text(if (result == null) "正在读取漫画…" else "无法读取漫画") },
        text = {
            if (result == null) CircularProgressIndicator(color = HuangguoColors.MangoGold)
            else Text(result?.exceptionOrNull()?.message ?: "请关闭后重新打开")
        },
        confirmButton = {
            if (result?.isFailure == true) TextButton(onClick = { retry++ }) { Text("重试") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
