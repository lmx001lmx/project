package com.huangguo.drama.ui.agent

import android.widget.Toast
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicShareHelper
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun AgentComicRuntime.exportComicOmnibus(ids: List<String>, title: String, pdf: Boolean, cbz: Boolean, includeCoverAndToc: Boolean) {
    val pipeline = comicGenerationPipeline ?: return
    fun exportOmnibus() = launchComicTask("导出漫画合集") { progress ->
        progress("正在按所选顺序装订 ${ids.size} 话…")
        val authorWatermark = activeComicChapter?.authorName?.trim().orEmpty()
        val (files, messages) = withContext(Dispatchers.IO) {
            val result = pipeline.composeOmnibusExport(
                projectId = pid,
                chapterIds = ids,
                omnibusTitle = title,
                exportPdf = pdf,
                exportCbz = cbz,
                includeCoverAndToc = includeCoverAndToc,
                authorWatermark = authorWatermark,
                requireVision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) != null
            )
            val documents = listOf("PDF" to result.exportedPdfPath, "CBZ" to result.exportedCbzPath)
                .filter { it.second.isNotBlank() }
            val saved = documents
                .map { (format, path) ->
                    val file = File(path)
                    val name = ComicShareHelper.buildComicExportFileName(title, 1, "合集", file.extension)
                    val ctx = coroutineContext
                    formatComicDocumentDelivery(format, file,
                        ComicShareHelper.saveDocumentToDownloads(context, file, displayName = name) {
                            ctx.ensureActive()
                        })
                }
            documents.map { File(it.second) } to saved
        }
        currentCoroutineContext()[ComicCallBudget]?.verify()
        omnibusFiles = files
        Toast.makeText(context, messages.joinToString("\n"), Toast.LENGTH_LONG).show()
    }
    runWithLegacyStoragePermission { exportOmnibus() }
}

internal fun AgentComicRuntime.exportComic(requestedChapterId: String?, exportPdf: Boolean, exportCbz: Boolean) {
    val pipeline = comicGenerationPipeline ?: return
    runWithLegacyStoragePermission {
        launchComicTask("导出漫画") {
            val target = loadExact(requestedChapterId ?: checkNotNull(activeComicChapter).id)
            val exported = withContext(Dispatchers.IO) {
                pipeline.composeAndExportChapter(pid, target.id, exportPdf = exportPdf, exportCbz = exportCbz,
                    requireVision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) != null,
                    expectedChapter = target)
            }
            check(exported.exportedVersion == exported.contentVersion && exported.exportPaths().isNotEmpty()) { "漫画成品无效" }
            check(!exportPdf || exported.exportedPdfPath.isNotBlank()) { "未生成 PDF" }
            check(!exportCbz || exported.exportedCbzPath.isNotBlank()) { "未生成 CBZ" }
            val projectTitle = activeProject?.title?.ifBlank { exported.title } ?: exported.title
            val chapterTag = ComicShareHelper.buildChapterExportTag(exported)
            var savedCount = 0
            suspend fun deliver(): String = withContext(Dispatchers.IO) {
                val ctx = coroutineContext
                val hasPdf = exportPdf && exported.exportedPdfPath.isNotBlank()
                val hasCbz = exportCbz && exported.exportedCbzPath.isNotBlank()
                if (hasPdf || hasCbz) {
                    val messages = mutableListOf<String>()
                    if (hasPdf) {
                        val pdfFile = File(exported.exportedPdfPath)
                        val displayName = ComicShareHelper.buildComicExportFileName(
                            projectTitle = projectTitle,
                            chapterNumber = exported.chapterNumber,
                            suffix = "漫画书",
                            extension = "pdf",
                            chapterTagOverride = chapterTag
                        )
                        val saved = ComicShareHelper.saveDocumentToDownloads(
                            context = context,
                            docFile = pdfFile,
                            displayName = displayName,
                            checkActive = { ctx.ensureActive() }
                        )
                        messages += formatComicDocumentDelivery("PDF", pdfFile, saved)
                    }
                    if (hasCbz) {
                        val cbzFile = File(exported.exportedCbzPath)
                        val displayName = ComicShareHelper.buildComicExportFileName(
                            projectTitle = projectTitle,
                            chapterNumber = exported.chapterNumber,
                            suffix = "漫画包",
                            extension = "cbz",
                            chapterTagOverride = chapterTag
                        )
                        val saved = ComicShareHelper.saveDocumentToDownloads(
                            context = context,
                            docFile = cbzFile,
                            displayName = displayName,
                            checkActive = { ctx.ensureActive() }
                        )
                        messages += formatComicDocumentDelivery("CBZ 漫画包", cbzFile, saved)
                    }
                    messages.joinToString("\n")
                } else {
                        val imagePaths = exported.renderedImagePaths()
                        val savedTargets = mutableListOf<String>()
                        var lastError = ""
                        imagePaths.forEachIndexed { idx, path ->
                            ctx.ensureActive()
                            val imgFile = File(path)
                            if (ComicShareHelper.isSafeExportFile(imgFile)) {
                                val displayName = ComicShareHelper.buildComicExportFileName(
                                    projectTitle = projectTitle,
                                    chapterNumber = exported.chapterNumber,
                                    suffix = String.format(java.util.Locale.ROOT, "P%02d", idx + 1),
                                    extension = "png",
                                    chapterTagOverride = chapterTag
                                )
                                val result = ComicShareHelper.saveImageToGallery(
                                    context, imgFile, displayName = displayName,
                                    checkActive = { ctx.ensureActive() }
                                )
                                val targetUri = result.getOrNull()
                                if (targetUri != null) {
                                    savedCount++
                                    savedTargets += targetUri
                                } else {
                                    lastError = result.exceptionOrNull()?.message.orEmpty()
                                }
                            }
                        }
                        when {
                            savedCount == imagePaths.size && savedCount > 0 && savedTargets.all { it.startsWith("content://") } ->
                                "已保存 $savedCount 张高清漫画图到系统相册 Pictures/HuangguoComic"
                            savedCount == imagePaths.size && savedCount > 0 -> {
                                val dir = File(savedTargets.first()).parent ?: savedTargets.first()
                                "已保存 $savedCount 张高清漫画图到 $dir"
                            }
                            savedCount > 0 ->
                                "应用内已合成 ${imagePaths.size} 张，已保存 $savedCount 张"
                            else ->
                                "应用内已合成 ${imagePaths.size} 张，未保存到系统相册" +
                                    if (lastError.isNotBlank()) "（$lastError）" else ""
                        }
                    }
                }
            val deliveryMsg = try {
                deliver().also { currentCoroutineContext()[ComicCallBudget]?.verify() }
            } catch (cancelled: CancellationException) {
                if (savedCount > 0 && isCurrent()) {
                    Toast.makeText(context, "导出已停止，已保存 $savedCount 张到系统相册", Toast.LENGTH_LONG).show()
                }
                throw cancelled
            }
            activeComicChapter = exported
            Toast.makeText(context, deliveryMsg, Toast.LENGTH_LONG).show()
        }
    }
}
