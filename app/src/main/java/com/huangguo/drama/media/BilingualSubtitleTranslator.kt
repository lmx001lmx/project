package com.huangguo.drama.media

import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

@Serializable
data class BilingualSubtitleSidecar(
    val version: Int = 1,
    val targetLang: String = "en",
    val updatedAtEpochMs: Long = 0L,
    val manualOverrideShotIds: Set<String> = emptySet(),
    val lines: Map<String, BilingualLine> = emptyMap()
)

/**
 * 双语字幕翻译编排与 Sidecar 持久化存储。
 *
 * - 将 `shotId -> BilingualLine` 缓存在项目目录的 `bilingual_subtitles.json` 中
 * - 支持人工编辑覆盖译文并在后续自动翻译时保留人工覆盖
 * - 当远程/自定义 `llmTranslator` 缺失或异常时，提供确定性离线原文占位回退，不抛未捕获异常
 */
object BilingualSubtitleTranslator {

    const val SIDECAR_FILE_NAME = "bilingual_subtitles.json"

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    fun sidecarFile(projectDir: File): File = File(projectDir, SIDECAR_FILE_NAME)

    /**
     * 读取项目目录下的 `bilingual_subtitles.json` 缓存；文件不存在或损坏时安全返回空映射。
     */
    fun loadSidecar(projectDir: File): Map<String, BilingualLine> =
        readSidecarPayload(projectDir).lines

    /**
     * 读取完整的 sidecar 结构体（包含目标语言及手动覆盖标记）。
     */
    fun readSidecarPayload(projectDir: File): BilingualSubtitleSidecar {
        val file = sidecarFile(projectDir)
        if (!file.exists() || !file.isFile) {
            return BilingualSubtitleSidecar()
        }
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) {
                BilingualSubtitleSidecar()
            } else {
                json.decodeFromString<BilingualSubtitleSidecar>(raw)
            }
        }.getOrDefault(BilingualSubtitleSidecar())
    }

    /**
     * 将 `shotId -> BilingualLine` 原子持久化写入 `bilingual_subtitles.json`。
     */
    fun saveSidecar(
        projectDir: File,
        lines: Map<String, BilingualLine>,
        targetLang: String = "en",
        manualOverrideShotIds: Set<String> = emptySet()
    ): File {
        val payload = BilingualSubtitleSidecar(
            version = 1,
            targetLang = normalizeLang(targetLang),
            updatedAtEpochMs = System.currentTimeMillis(),
            manualOverrideShotIds = manualOverrideShotIds.filter { it in lines }.toSet(),
            lines = lines
        )
        val encoded = json.encodeToString(payload)
        return AssSubtitleExporter.writeAtomically(encoded, sidecarFile(projectDir))
    }

    /**
     * 手动编辑并覆盖指定分镜的译文，持久化至 `bilingual_subtitles.json` 并标记为人工覆盖。
     */
    fun updateManualTranslation(
        projectDir: File,
        shotId: String,
        primaryText: String,
        translatedText: String,
        speaker: String = "",
        isNarration: Boolean = false,
        targetLang: String = "en"
    ): BilingualLine {
        val existing = readSidecarPayload(projectDir)
        val previous = existing.lines[shotId]
        val line = BilingualLine(
            shotId = shotId,
            primaryText = primaryText.trim().ifEmpty { previous?.primaryText.orEmpty() },
            translatedText = translatedText.trim(),
            speaker = speaker.trim().ifEmpty { previous?.speaker.orEmpty() },
            isNarration = isNarration
        )
        val updatedLines = LinkedHashMap(existing.lines)
        updatedLines[shotId] = line
        val updatedOverrides = existing.manualOverrideShotIds + shotId
        runCatching {
            saveSidecar(
                projectDir = projectDir,
                lines = updatedLines,
                targetLang = targetLang,
                manualOverrideShotIds = updatedOverrides
            )
        }
        return line
    }

    /**
     * 清除指定分镜的人工覆盖标记，允许后续自动翻译刷新。
     */
    fun clearManualOverride(projectDir: File, shotId: String) {
        val existing = readSidecarPayload(projectDir)
        if (shotId !in existing.manualOverrideShotIds) return
        runCatching {
            saveSidecar(
                projectDir = projectDir,
                lines = existing.lines,
                targetLang = existing.targetLang,
                manualOverrideShotIds = existing.manualOverrideShotIds - shotId
            )
        }
    }

    /**
     * 编排整集分镜的双语字幕翻译并同步缓存到 `projectDir/bilingual_subtitles.json`。
     *
     * - 优先保留人工编辑覆盖的译文（`manualOverrideShotIds`）
     * - 命中同语种同原文的有效缓存直接复用
     * - 调用 `llmTranslator` 翻译剩余条目；若 `llmTranslator` 为空或抛出非取消异常，则自动降级为确定性离线占位译文，不抛出未捕获异常
     */
    suspend fun translateEpisodeShots(
        projectDir: File,
        episode: EpisodeEntity,
        shots: List<StoryboardShotEntity>,
        targetLang: String = "en",
        llmTranslator: (suspend (List<Pair<String, String>>) -> Map<String, String>)? = null
    ): Map<String, BilingualLine> {
        val normalizedLang = normalizeLang(targetLang)
        val existingPayload = readSidecarPayload(projectDir)
        val sameLangCache = existingPayload.targetLang.equals(normalizedLang, ignoreCase = true)
        val sortedShots = shots.sortedBy { it.shotIndex }

        data class ExtractedShotText(
            val shotId: String,
            val primaryText: String,
            val speaker: String,
            val isNarration: Boolean
        )

        val extracted = mutableListOf<ExtractedShotText>()
        for (shot in sortedShots) {
            val cleanDialogue = AssSubtitleExporter.sanitizeSubtitleText(shot.dialogue)
            val cleanNarration = AssSubtitleExporter.sanitizeSubtitleText(shot.narration)
            if (cleanDialogue.isEmpty() && cleanNarration.isEmpty()) continue

            val isNarration = cleanDialogue.isEmpty()
            val primaryText = when {
                cleanDialogue.isNotEmpty() && cleanNarration.isEmpty() -> cleanDialogue
                cleanDialogue.isEmpty() -> cleanNarration
                else -> "$cleanNarration $cleanDialogue"
            }
            val speaker = if (isNarration) {
                "Narrator"
            } else {
                AssSubtitleExporter.extractSpeaker(shot)
            }
            extracted += ExtractedShotText(
                shotId = shot.id,
                primaryText = primaryText,
                speaker = speaker,
                isNarration = isNarration
            )
        }

        val resolvedByShotId = HashMap<String, BilingualLine>(extracted.size)
        val pendingForLlm = mutableListOf<Pair<String, String>>()
        val pendingMeta = LinkedHashMap<String, ExtractedShotText>()

        for (item in extracted) {
            val cached = existingPayload.lines[item.shotId]
            val isManualOverride = item.shotId in existingPayload.manualOverrideShotIds &&
                cached != null &&
                cached.translatedText.isNotBlank()

            if (isManualOverride && cached != null) {
                resolvedByShotId[item.shotId] = cached.copy(
                    primaryText = item.primaryText,
                    speaker = cached.speaker.ifBlank { item.speaker },
                    isNarration = item.isNarration
                )
                continue
            }

            val isUsableAutoCache = sameLangCache &&
                cached != null &&
                cached.primaryText == item.primaryText &&
                cached.translatedText.isNotBlank() &&
                (llmTranslator == null || !isOfflineFallbackPlaceholder(cached.translatedText, normalizedLang))

            if (isUsableAutoCache && cached != null) {
                resolvedByShotId[item.shotId] = cached.copy(
                    speaker = item.speaker,
                    isNarration = item.isNarration
                )
            } else {
                pendingForLlm += (item.shotId to item.primaryText)
                pendingMeta[item.shotId] = item
            }
        }

        val remoteTranslations: Map<String, String> = if (llmTranslator != null && pendingForLlm.isNotEmpty()) {
            try {
                llmTranslator(pendingForLlm)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyMap()
            }
        } else {
            emptyMap()
        }

        for ((shotId, item) in pendingMeta) {
            val translatedText = remoteTranslations[shotId]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: buildOfflineFallbackTranslation(item.primaryText, normalizedLang)
            resolvedByShotId[shotId] = BilingualLine(
                shotId = shotId,
                primaryText = item.primaryText,
                translatedText = translatedText,
                speaker = item.speaker,
                isNarration = item.isNarration
            )
        }

        // 按分镜顺序组装本集结果
        val episodeResult = LinkedHashMap<String, BilingualLine>(extracted.size)
        for (item in extracted) {
            resolvedByShotId[item.shotId]?.let { episodeResult[item.shotId] = it }
        }

        // 保留项目内其他剧集的已缓存分镜，仅合并本集结果
        val mergedStore = LinkedHashMap(existingPayload.lines)
        for ((shotId, line) in episodeResult) {
            mergedStore[shotId] = line
        }

        if (episode.id.isNotBlank() || mergedStore.isNotEmpty()) {
            runCatching {
                saveSidecar(
                    projectDir = projectDir,
                    lines = mergedStore,
                    targetLang = normalizedLang,
                    manualOverrideShotIds = existingPayload.manualOverrideShotIds
                )
            }
        }

        return episodeResult
    }

    /**
     * 确定性离线原文占位回退，保证任何异常或无网络环境下都有稳定可渲染的译文占位。
     */
    fun buildOfflineFallbackTranslation(primaryText: String, targetLang: String = "en"): String {
        val clean = primaryText.trim()
        if (clean.isEmpty()) return ""
        val langTag = normalizeLang(targetLang).uppercase(Locale.US)
        return "[$langTag] $clean"
    }

    private fun isOfflineFallbackPlaceholder(text: String, targetLang: String): Boolean {
        val prefix = "[${normalizeLang(targetLang).uppercase(Locale.US)}] "
        return text.startsWith(prefix)
    }

    private fun normalizeLang(targetLang: String): String =
        targetLang.trim().lowercase(Locale.ROOT).ifEmpty { "en" }
}
