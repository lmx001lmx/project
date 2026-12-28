package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.ComicAspectRatio

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

internal fun resolveDocumentDisplayName(context: Context, uri: Uri): String {
    val queried = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()
    return queried?.trim()?.takeIf { it.isNotEmpty() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
}

internal suspend fun executeProjectBackupImport(
    context: Context,
    uri: Uri,
    importer: suspend (File) -> Result<DramaProject>
): String {
    var tempFile: File? = null
    return try {
        val stagedFile = withContext(Dispatchers.IO) {
            val file = File.createTempFile("project_backup_import_", ".json", context.cacheDir)
            tempFile = file
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                input.stageWorkbenchImport(file, "json")
                true
            } ?: false
            if (copied && file.exists() && file.length() > 0L) file else null
        }
        if (stagedFile == null) {
            "导入失败：无法读取所选备份文件"
        } else {
            importer(stagedFile).fold(
                onSuccess = { imported -> "已成功导入项目备份：${imported.title}" },
                onFailure = { err -> "导入项目备份失败：${err.message ?: "JSON 格式无效"}" }
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "导入项目备份异常：${e.message ?: "未知错误"}"
    } finally {
        tempFile?.let { file ->
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { file.delete() }
            }
        }
    }
}

internal suspend fun executePortableZipImport(
    context: Context,
    uri: Uri,
    importer: suspend (File) -> Result<DramaProject>
): String {
    var tempFile: File? = null
    return try {
        val stagedFile = withContext(Dispatchers.IO) {
            val file = File.createTempFile("portable_project_import_", ".zip", context.cacheDir)
            tempFile = file
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                input.stageWorkbenchImport(file, "zip")
                true
            } ?: false
            if (copied && file.exists() && file.length() > 0L) file else null
        }
        if (stagedFile == null) {
            "导入失败：无法读取所选工程包 (.zip)"
        } else {
            importer(stagedFile).fold(
                onSuccess = { imported -> "已成功导入工程包：${imported.title}" },
                onFailure = { err -> "导入工程包失败：${err.message ?: "ZIP 格式或内容无效"}" }
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "导入工程包异常：${e.message ?: "未知错误"}"
    } finally {
        tempFile?.let { file ->
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { file.delete() }
            }
        }
    }
}

internal suspend fun executeNovelFileImport(
    context: Context,
    uri: Uri,
    displayName: String,
    onImportNovelDocx: (suspend (InputStream, String, DramaGenre, String) -> Result<DramaProject>)?,
    onImportNovelMarkdown: (suspend (String, String, DramaGenre, String) -> Result<DramaProject>)?,
    onImportNovelFileAsProject: (suspend (File, String, DramaGenre, String) -> Result<DramaProject>)?
): String {
    val rawExt = displayName.substringAfterLast('.', "").trim().lowercase()
    val mime = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.getType(uri) }.getOrNull()
    }.orEmpty().substringBefore(';').trim().lowercase()
    val ext = when {
        rawExt in setOf("docx", "md", "markdown", "epub", "txt") -> rawExt
        mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        mime == "application/epub+zip" || mime.contains("epub") -> "epub"
        mime in setOf("text/markdown", "text/x-markdown") || mime.contains("markdown") -> "md"
        mime == "text/plain" -> "txt"
        else -> rawExt
    }
    val defaultTitle = displayName.substringBeforeLast('.').trim().ifBlank { "导入小说项目" }
    var tempFile: File? = null
    return try {
        val result: Result<DramaProject> = when (ext) {
            "docx" -> {
                if (onImportNovelDocx == null) {
                    Result.failure(IllegalStateException("当前环境暂未接入 .docx 小说导入服务"))
                } else {
                    val stagedFile = withContext(Dispatchers.IO) {
                        val cached = File.createTempFile("novel_import_", ".docx", context.cacheDir)
                        tempFile = cached
                        val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                            input.stageWorkbenchImport(cached, "docx")
                            true
                        } ?: false
                        if (copied && cached.exists() && cached.length() > 0L) cached else null
                    }
                    if (stagedFile == null) {
                        Result.failure(IllegalStateException("无法读取所选 .docx 文件"))
                    } else {
                        withContext(Dispatchers.IO) {
                            stagedFile.inputStream().buffered().use { stream ->
                                onImportNovelDocx(
                                    stream,
                                    defaultTitle,
                                    DramaGenre.NOVEL_GENERAL,
                                    ComicAspectRatio.PORTRAIT_3_4.ratio
                                )
                            }
                        }
                    }
                }
            }
            "md", "markdown" -> {
                if (onImportNovelMarkdown == null) {
                    Result.failure(IllegalStateException("当前环境暂未接入 .md 小说导入服务"))
                } else {
                    val rawText = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readWorkbenchText() }
                    }
                    if (rawText == null) {
                        Result.failure(IllegalStateException("无法读取所选 Markdown 文件"))
                    } else if (rawText.isBlank()) {
                        Result.failure(IllegalStateException("所选 Markdown 文件为空"))
                    } else {
                        onImportNovelMarkdown(
                            rawText,
                            defaultTitle,
                            DramaGenre.NOVEL_GENERAL,
                            ComicAspectRatio.PORTRAIT_3_4.ratio
                        )
                    }
                }
            }
            "epub", "txt", "" -> {
                when {
                    onImportNovelFileAsProject != null -> {
                        val resolvedExt = ext.ifBlank { "txt" }
                        val stagedFile = withContext(Dispatchers.IO) {
                            val cached = File.createTempFile("novel_import_", ".$resolvedExt", context.cacheDir)
                            tempFile = cached
                            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                                input.stageWorkbenchImport(cached, resolvedExt)
                                true
                            } ?: false
                            if (copied && cached.exists() && cached.length() > 0L) cached else null
                        }
                        if (stagedFile == null) {
                            Result.failure(IllegalStateException("无法读取所选小说文件"))
                        } else {
                            onImportNovelFileAsProject(
                                stagedFile,
                                defaultTitle,
                                DramaGenre.NOVEL_GENERAL,
                                ComicAspectRatio.PORTRAIT_3_4.ratio
                            )
                        }
                    }
                    ext != "epub" && onImportNovelMarkdown != null -> {
                        val rawText = withContext(Dispatchers.IO) {
                            context.contentResolver.openInputStream(uri)?.use { it.readWorkbenchText() }
                        }
                        if (rawText == null) {
                            Result.failure(IllegalStateException("无法读取所选小说文件"))
                        } else if (rawText.isBlank()) {
                            Result.failure(IllegalStateException("所选小说文件为空"))
                        } else {
                            onImportNovelMarkdown(
                                rawText,
                                defaultTitle,
                                DramaGenre.NOVEL_GENERAL,
                                ComicAspectRatio.PORTRAIT_3_4.ratio
                            )
                        }
                    }
                    else -> Result.failure(IllegalStateException("当前环境暂未接入 .$ext 小说导入服务"))
                }
            }
            else -> Result.failure(IllegalStateException("暂不支持 .$ext 格式，请选择 .txt / .epub / .docx / .md"))
        }
        result.fold(
            onSuccess = { imported -> "已导入小说项目：${imported.title}" },
            onFailure = { err -> "导入小说失败：${err.message ?: "文件解析异常"}" }
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: OutOfMemoryError) {
        "导入小说失败：文件过大导致内存不足，请拆分后重试"
    } catch (e: Exception) {
        "导入小说异常：${e.message ?: "未知错误"}"
    } finally {
        tempFile?.let { file ->
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { file.delete() }
            }
        }
    }
}
