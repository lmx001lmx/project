package com.huangguo.drama.comic

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** A paid result may already exist. This is neither a cache miss nor a budget refill request. */
internal class ComicCheckpointException(stage: String, cause: Exception) : IllegalStateException(
    "无法核实${stage}断点，已暂停以免重复付费。请检查存储或恢复原文件后重试。", cause
)

internal inline fun <T> withComicCheckpoint(stage: String, block: () -> T): T = try {
    block()
} catch (error: Exception) {
    error.rethrowComicStop()
    throw ComicCheckpointException(stage, error)
}

internal fun comicRequestDigest(vararg fields: String?): String =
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

internal fun File.writePaidCheckpoint(content: String) {
    val record = PaidCheckpoint(content, content.encodeUtf8().sha256().hex())
    val bytes = Json.encodeToString(record).toByteArray()
    ComicExporter.writeFileAtomically(this) { it.write(bytes) }
}

@Serializable
internal data class PaidComicPart(val promptDigest: String, val chapter: ComicChapter)

@Serializable
internal data class AdaptResumeCheckpoint(
    val requestDigest: String,
    val chunkCount: Int,
    val completedParts: Map<Int, PaidComicPart>
)

internal fun File.loadAdaptationParts(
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
    saved.completedParts.forEach { (index, part) ->
        counts[index]?.let { check(part.chapter.panels.size == it) }
    }
    return saved.completedParts.toMutableMap()
}

@Serializable
internal data class PaidCandidate(val candidate: ComicPanelCandidate, val imageDigest: String)

@Serializable
internal data class CandidateResumeCheckpoint(
    val requestDigest: String,
    val reviewDigest: String,
    val rootSeed: Long,
    val completed: Map<Int, PaidCandidate>
)

internal fun File.loadCandidateCheckpoint(digest: String, count: Int): CandidateResumeCheckpoint? {
    val directory = checkNotNull(parentFile)
    val content = readPaidCheckpoint()
    if (content == null) {
        // The process may have stopped after publishing the first image but before the manifest.
        check(Files.notExists(directory.toPath()) || directory.listFiles()?.none { it.name.startsWith("cand_") } == true)
        return null
    }
    val saved = Json.decodeFromString<CandidateResumeCheckpoint>(content)
    check(saved.completed.size in 1..4 && saved.completed.keys == (0 until saved.completed.size).toSet())
    // A later image may have been published just before a crash, leaving the previous
    // valid manifest behind. Never treat that paid slot as a new request either.
    val recorded = saved.completed.values.map { File(it.candidate.imagePath).name }.toSet()
    check(directory.listFiles()?.none { it.name.startsWith("cand_${digest}_") && it.name !in recorded } == true)
    if (saved.requestDigest != digest) return null
    check(saved.completed.size <= count)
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
