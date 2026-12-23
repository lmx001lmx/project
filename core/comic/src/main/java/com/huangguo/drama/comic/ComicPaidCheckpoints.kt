package com.huangguo.drama.comic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A paid result may already exist. This is neither a cache miss nor a budget refill request. */
class ComicCheckpointException(stage: String, cause: Exception) : IllegalStateException(
    "无法核实${stage}断点，已暂停以免重复付费。请检查存储或恢复原文件后重试。", cause
)

inline fun <T> withComicCheckpoint(stage: String, block: () -> T): T = try {
    block()
} catch (error: Exception) {
    error.rethrowComicStop()
    throw ComicCheckpointException(stage, error)
}

fun comicRequestDigest(vararg fields: String?): String =
    Json.encodeToString(fields.toList()).encodeUtf8().sha256().hex()

// Check the serialized result, not a re-encoding of a model whose defaults include timestamps.
@Serializable
private data class PaidCheckpoint(val content: String, val sha256: String)

private fun File.readPaidCheckpoint(): String? {
    if (Files.notExists(toPath(), LinkOption.NOFOLLOW_LINKS)) return null
    check(Files.isRegularFile(toPath(), LinkOption.NOFOLLOW_LINKS))
    val record = Json.decodeFromString<PaidCheckpoint>(readText())
    check(record.content.encodeUtf8().sha256().hex() == record.sha256)
    return record.content
}

fun File.writePaidCheckpoint(content: String) {
    val record = PaidCheckpoint(content, content.encodeUtf8().sha256().hex())
    val bytes = Json.encodeToString(record).toByteArray()
    ComicExporter.writeFileAtomically(this) { it.write(bytes) }
}

// A direct Agent call has no queue manifest. Pin its generated IDs before the first request,
// but retire the record after success so an intentional new edition still gets fresh IDs.
@Serializable
private data class AgentDraftCheckpoint(
    val digest: String,
    val batchId: String,
    val completed: List<ComicBatchRevision> = emptyList()
)

private val activeAgentDrafts = ConcurrentHashMap.newKeySet<File>()

suspend fun ComicBookStore.resumeAgentDraft(
    projectId: String,
    digest: String,
    parts: List<ComicEpisodeSplitPart>,
    onFirstSaved: (ComicChapter) -> Unit,
    adapt: suspend (index: Int, chapterId: String, firstId: String, previous: ComicChapter?) -> ComicChapter
): List<ComicChapter> = withContext(Dispatchers.IO) {
    trackProjectJob(projectId, checkNotNull(currentCoroutineContext()[Job]))
    val stage = "对话改编"
    val file = withComicCheckpoint(stage) { agentDraftResumeFile(projectId, digest) }
    val owner = withComicCheckpoint(stage) { file.canonicalFile }
    check(activeAgentDrafts.add(owner)) { "相同的漫画改编正在进行，请稍后再试" }
    try {
        var plan = withComicCheckpoint(stage) {
            val content = file.readPaidCheckpoint()
            if (content == null) {
                AgentDraftCheckpoint(digest, UUID.randomUUID().toString().replace("-", "")).also {
                    file.writePaidCheckpoint(Json.encodeToString(it))
                }
            } else Json.decodeFromString<AgentDraftCheckpoint>(content).also {
                check(it.digest == digest && normalizeComicBatchId(it.batchId) == it.batchId && it.completed.size <= parts.size)
            }
        }
        val ids = parts.mapIndexed { index, part ->
            val token = UUID.nameUUIDFromBytes("${plan.batchId}:$index".toByteArray())
            "comic_ch_${part.chapterNumber}_$token"
        }
        val result = mutableListOf<ComicChapter>()
        for ((index, id) in ids.withIndex()) {
            currentCoroutineContext().ensureActive()
            val revision = plan.completed.getOrNull(index)
            val live = withComicCheckpoint(stage) { loadChapter(projectId, id) }
            val saved = if (live != null) {
                // An interruption between chapter commit and checkpoint update is recoverable only
                // from the exact draft stamped by our guard. Never adopt a replacement or an edit.
                if (live.lastProductionBatchId != plan.batchId || live.sourceNovelText != parts[index].text ||
                    live.panels.isEmpty() || (revision != null && revision != ComicBatchRevision(live.createdAtMs, live.contentVersion))) {
                    throw ComicResumeConflict()
                }
                live
            } else {
                if (revision != null) throw ComicResumeConflict()
                withContext(ComicBatchGuard(id, null, plan.batchId)) { adapt(index, id, ids.first(), result.lastOrNull()) }
            }
            if (revision == null) {
                plan = plan.copy(completed = plan.completed + ComicBatchRevision(saved.createdAtMs, saved.contentVersion))
                withComicCheckpoint(stage) { file.writePaidCheckpoint(Json.encodeToString(plan)) }
            }
            if (index == 0) onFirstSaved(saved)
            result += saved
        }
        currentCoroutineContext().ensureActive()
        withComicCheckpoint(stage) { Files.delete(file.toPath()) }
        result
    } finally {
        activeAgentDrafts.remove(owner)
    }
}

@Serializable
data class PaidComicPart(val promptDigest: String, val chapter: ComicChapter)

@Serializable
data class AdaptResumeCheckpoint(
    val requestDigest: String,
    val chunkCount: Int,
    val completedParts: Map<Int, PaidComicPart>
)

fun File.loadAdaptationParts(
    digest: String, projectId: String, chapterId: String, counts: List<Int?>
): MutableMap<Int, PaidComicPart> {
    val content = readPaidCheckpoint() ?: return mutableMapOf()
    val saved = Json.decodeFromString<AdaptResumeCheckpoint>(content)
    check(saved.completedParts.isNotEmpty())
    saved.completedParts.forEach { (index, part) ->
        check(index in 0 until saved.chunkCount && part.promptDigest.isNotBlank())
        check(part.chapter.projectId == projectId && part.chapter.id == chapterId && part.chapter.panels.isNotEmpty())
    }
    if (saved.requestDigest != digest) return mutableMapOf()
    check(saved.chunkCount == counts.size)
    return saved.completedParts.toMutableMap()
}

@Serializable
data class PaidCandidate(val candidate: ComicPanelCandidate, val imageDigest: String)

@Serializable
data class CandidateResumeCheckpoint(
    val requestDigest: String,
    val reviewDigest: String,
    val rootSeed: Long,
    val completed: Map<Int, PaidCandidate>
)

fun File.loadCandidateCheckpoint(digest: String, count: Int): CandidateResumeCheckpoint? {
    val directory = checkNotNull(parentFile)
    val content = readPaidCheckpoint()
    if (content == null) {
        // The process may have stopped after publishing the first image but before the manifest.
        check(Files.notExists(directory.toPath()) || directory.listFiles()?.none { it.name.startsWith("cand_") } == true)
        return null
    }
    val saved = Json.decodeFromString<CandidateResumeCheckpoint>(content)
    check(saved.completed.size in 1..4 && saved.completed.keys.all { it in 0..3 })
    // A later image may have been published just before a crash, leaving the previous
    // valid manifest behind. Never treat that paid slot as a new request either.
    val recorded = saved.completed.values.map { File(it.candidate.imagePath).name }.toSet()
    check(directory.listFiles()?.none { it.name.startsWith("cand_${digest}_") && it.name !in recorded } == true)
    if (saved.requestDigest != digest) return null
    check(saved.completed.size <= count && saved.completed.keys.all { it in 0 until count })
    saved.completed.forEach { (index, entry) ->
        val candidate = entry.candidate
        val image = File(candidate.imagePath)
        check(candidate.seed == saved.rootSeed + (index + 1) * 97L)
        check(image.name == "cand_${digest}_${candidate.id}.png" && image.canonicalFile.parentFile == directory.canonicalFile)
        check(Files.isRegularFile(image.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            ComicPublishManifest.sha256Hex(image) == entry.imageDigest && ComicExporter.isDecodableImage(image))
    }
    return saved
}

@Serializable
private data class PaidPanelImage(
    val requestDigest: String,
    val imageDigest: String,
    val regionReport: ComicRegionEditReport? = null
)

@Serializable
private data class PaidPanelReview(val digest: String, val report: ComicPanelQualityReport)

fun File.loadPaidPanelReview(digest: String): ComicPanelQualityReport? {
    val saved = readPaidCheckpoint()?.let { Json.decodeFromString<PaidPanelReview>(it) } ?: return null
    return saved.report.takeIf { saved.digest == digest && it.status != ComicQualityStatus.VISION_ERROR }
}

fun File.savePaidPanelReview(digest: String, report: ComicPanelQualityReport) {
    if (report.status != ComicQualityStatus.VISION_ERROR) {
        writePaidCheckpoint(Json.encodeToString(PaidPanelReview(digest, report)))
    }
}

data class ResumedPanelImage(val file: File, val regionReport: ComicRegionEditReport?)

fun File.loadPaidPanelImage(digest: String): ResumedPanelImage? {
    val image = File(checkNotNull(parentFile), "image.png")
    val content = readPaidCheckpoint()
    if (content == null) {
        check(Files.notExists(image.toPath(), LinkOption.NOFOLLOW_LINKS))
        return null
    }
    val saved = Json.decodeFromString<PaidPanelImage>(content)
    check(saved.requestDigest == digest)
    check(Files.isRegularFile(image.toPath(), LinkOption.NOFOLLOW_LINKS) &&
        ComicPublishManifest.sha256Hex(image) == saved.imageDigest && ComicExporter.isDecodableImage(image))
    return ResumedPanelImage(image, saved.regionReport)
}

fun File.savePaidPanelImage(digest: String, source: File, regionReport: ComicRegionEditReport? = null) {
    val image = File(checkNotNull(parentFile), "image.png")
    val imageDigest = ComicPublishManifest.sha256Hex(source)
    ComicExporter.writeFileAtomically(image) { sink -> source.inputStream().use { it.copyTo(sink) } }
    writePaidCheckpoint(Json.encodeToString(PaidPanelImage(digest, imageDigest, regionReport)))
}
