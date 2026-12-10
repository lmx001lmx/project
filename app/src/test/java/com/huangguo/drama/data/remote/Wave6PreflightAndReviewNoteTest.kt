package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNoteStore
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Wave6PreflightAndReviewNoteTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val checker = ProductionPreflightChecker(OkHttpClient())

    private fun readyVideoConfig() = VideoModelConfig(
        providerType = VideoProviderType.SEEDANCE,
        baseUrl = "https://api.example.com/v1",
        apiKey = "sk-video-ready"
    )

    private fun readyImageConfig() = ImageModelConfig(
        providerType = ImageProviderType.OPENAI_COMPAT,
        baseUrl = "https://api.example.com/v1",
        apiKey = "sk-image-ready"
    )

    private fun readyTtsConfig() = TtsModelConfig(
        providerType = TtsProviderType.OPENAI_COMPAT_TTS,
        baseUrl = "https://api.example.com/v1",
        apiKey = "sk-tts-ready"
    )

    private fun readyLipSyncConfig() = LipSyncModelConfig(
        providerType = LipSyncProviderType.DISABLED
    )

    private fun readyImageHostConfig() = ImageHostConfig(
        mode = ImageHostMode.LITTERBOX_FREE
    )

    private fun readyLlmConfig() = LlmModelConfig(
        baseUrl = "https://api.example.com/v1",
        apiKey = "sk-llm-ready",
        modelName = "deepseek-chat"
    )

    private fun sampleShot(
        id: String,
        shotIndex: Int,
        visualPrompt: String
    ) = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = shotIndex,
        visualPrompt = visualPrompt,
        dialogue = "测试台词"
    )

    @Test
    fun `runPreflightCheck blocks cloud production and deducts score on high risk prompt safety error`() = runTest {
        val baseline = checker.runPreflightCheck(
            videoConfig = readyVideoConfig(),
            backupVideoConfigs = emptyList(),
            imageConfig = readyImageConfig(),
            ttsConfig = readyTtsConfig(),
            lipSyncConfig = readyLipSyncConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false
        )
        assertTrue(baseline.readyForCloudProduction)
        assertEquals(6, baseline.items.size)

        val riskyShots = listOf(
            sampleShot(
                id = "shot_risk_1",
                shotIndex = 1,
                visualPrompt = "古战场特写，鲜血四溅，尸横遍野的血腥画面"
            )
        )
        val report = checker.runPreflightCheck(
            videoConfig = readyVideoConfig(),
            backupVideoConfigs = emptyList(),
            imageConfig = readyImageConfig(),
            ttsConfig = readyTtsConfig(),
            lipSyncConfig = readyLipSyncConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            shots = riskyShots
        )

        val safetyItem = report.items.firstOrNull { it.stage == ProductionPreflightChecker.STAGE_PROMPT_SAFETY }
        assertTrue(safetyItem != null)
        assertEquals(PreflightStatus.ERROR, safetyItem!!.status)
        assertFalse(report.readyForCloudProduction)
        assertTrue(
            "Expected overallScore (${report.overallScore}) to be lower than baseline (${baseline.overallScore})",
            report.overallScore < baseline.overallScore
        )
    }

    @Test
    fun `runPreflightCheck merges safe shots as READY without blocking cloud production`() = runTest {
        val safeShots = listOf(
            sampleShot(
                id = "shot_safe_1",
                shotIndex = 1,
                visualPrompt = "黄昏古道上侠客缓步前行，逆光剪影，电影级质感"
            )
        )

        val report = checker.runPreflightCheck(
            videoConfig = readyVideoConfig(),
            backupVideoConfigs = emptyList(),
            imageConfig = readyImageConfig(),
            ttsConfig = readyTtsConfig(),
            lipSyncConfig = readyLipSyncConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            shots = safeShots
        )

        val safetyItem = report.items.firstOrNull { it.stage == ProductionPreflightChecker.STAGE_PROMPT_SAFETY }
        assertTrue(safetyItem != null)
        assertEquals(PreflightStatus.READY, safetyItem!!.status)
        assertTrue(report.readyForCloudProduction)
    }

    @Test
    fun `runPreflightCheck emits STAGE_VIDEO WARN when circuit breaker has OPEN providers`() = runTest {
        val healths = listOf(
            ProviderHealthStatus(
                providerId = "seedance",
                state = CircuitState.OPEN,
                consecutiveFailures = 3,
                remainingCooldownMs = 45_000L,
                lastError = "HTTP 429 rate limit"
            ),
            ProviderHealthStatus(
                providerId = "kling",
                state = CircuitState.CLOSED,
                consecutiveFailures = 0,
                remainingCooldownMs = 0L,
                lastError = ""
            )
        )

        val report = checker.runPreflightCheck(
            videoConfig = readyVideoConfig(),
            backupVideoConfigs = emptyList(),
            imageConfig = readyImageConfig(),
            ttsConfig = readyTtsConfig(),
            lipSyncConfig = readyLipSyncConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            circuitBreakerHealths = healths
        )

        val circuitWarnItem = report.items.firstOrNull {
            it.stage == ProductionPreflightChecker.STAGE_VIDEO && it.status == PreflightStatus.WARN
        }
        assertTrue(circuitWarnItem != null)
        assertTrue(circuitWarnItem!!.providerName.contains("seedance"))
        assertTrue(circuitWarnItem.detail.contains("OPEN"))
        assertTrue(circuitWarnItem.detail.contains("45s"))
        assertTrue(circuitWarnItem.detail.contains("HTTP 429 rate limit"))
        assertTrue(report.readyForCloudProduction)
    }

    @Test
    fun `runPreflightCheck ignores non-OPEN circuit breaker states and combines safety error with OPEN warn`() = runTest {
        val nonOpenHealths = listOf(
            ProviderHealthStatus(
                providerId = "kling",
                state = CircuitState.HALF_OPEN,
                consecutiveFailures = 2,
                remainingCooldownMs = 0L,
                lastError = "timeout"
            )
        )
        val cleanReport = checker.runPreflightCheck(
            videoConfig = readyVideoConfig(),
            backupVideoConfigs = emptyList(),
            imageConfig = readyImageConfig(),
            ttsConfig = readyTtsConfig(),
            lipSyncConfig = readyLipSyncConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            circuitBreakerHealths = nonOpenHealths
        )
        assertEquals(6, cleanReport.items.size)

        val combinedReport = checker.runPreflightCheck(
            videoConfig = readyVideoConfig(),
            backupVideoConfigs = emptyList(),
            imageConfig = readyImageConfig(),
            ttsConfig = readyTtsConfig(),
            lipSyncConfig = readyLipSyncConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            shots = listOf(
                sampleShot(
                    id = "shot_gore",
                    shotIndex = 2,
                    visualPrompt = "反派被斩首，血肉模糊的特写镜头"
                )
            ),
            circuitBreakerHealths = listOf(
                ProviderHealthStatus(
                    providerId = "hailuo",
                    state = CircuitState.OPEN,
                    consecutiveFailures = 4,
                    remainingCooldownMs = 120_000L,
                    lastError = "HTTP 503 service unavailable"
                )
            )
        )

        assertTrue(
            combinedReport.items.any {
                it.stage == ProductionPreflightChecker.STAGE_PROMPT_SAFETY && it.status == PreflightStatus.ERROR
            }
        )
        assertTrue(
            combinedReport.items.any {
                it.stage == ProductionPreflightChecker.STAGE_VIDEO &&
                    it.status == PreflightStatus.WARN &&
                    it.providerName.contains("hailuo")
            }
        )
        assertFalse(combinedReport.readyForCloudProduction)
    }

    @Test
    fun `ShotReviewNoteStore persists and reloads timestampMs across instances and export import`() = runBlocking {
        val file = File(tempFolder.root, "review_notes_timecode.json")
        val store = ShotReviewNoteStore(file)

        val noteWithTimecode = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_1",
            tag = ReviewIssueTag.LIP_SYNC,
            comment = "第 3.45 秒口型偏慢",
            timestampMs = 3450L
        )
        val noteAtZero = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_1",
            tag = ReviewIssueTag.COMPOSITION,
            comment = "起幅构图偏左",
            timestampMs = 0L
        )
        val noteDefault = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_2",
            tag = ReviewIssueTag.ARTIFACT,
            comment = "未指定时间码的批注"
        )

        assertEquals(3450L, noteWithTimecode.timestampMs)
        assertEquals(0L, noteAtZero.timestampMs)
        assertEquals(-1L, noteDefault.timestampMs)

        // Fresh store instance reading from disk
        val reloaded = ShotReviewNoteStore(file).loadAll().associateBy { it.id }
        assertEquals(3, reloaded.size)
        assertEquals(3450L, reloaded.getValue(noteWithTimecode.id).timestampMs)
        assertEquals(0L, reloaded.getValue(noteAtZero.id).timestampMs)
        assertEquals(-1L, reloaded.getValue(noteDefault.id).timestampMs)

        // Export & import round-trip
        val exportedJson = store.exportProjectNotesJson("proj_1")
        assertTrue(exportedJson != null && exportedJson.contains("\"timestampMs\":3450"))

        val targetStore = ShotReviewNoteStore(File(tempFolder.root, "imported_notes.json"))
        val importedCount = targetStore.mergeImportedNotesJson(exportedJson!!)
        assertEquals(3, importedCount)
        val importedById = targetStore.loadAll().associateBy { it.id }
        assertEquals(3450L, importedById.getValue(noteWithTimecode.id).timestampMs)
        assertEquals(0L, importedById.getValue(noteAtZero.id).timestampMs)
        assertEquals(-1L, importedById.getValue(noteDefault.id).timestampMs)
    }

    @Test
    fun `ShotReviewNoteStore parses legacy JSON without timestampMs as -1L`() = runBlocking {
        val legacyJson = """
            [
              {
                "id": "legacy_note_1",
                "shotId": "shot_10",
                "episodeId": "ep_2",
                "projectId": "proj_legacy",
                "tagId": "outfit",
                "comment": "旧版数据无时间码字段",
                "resolved": false,
                "createdAt": 1700000000000,
                "resolvedAt": 0
              }
            ]
        """.trimIndent()

        val parsed = ShotReviewNoteStore.parseNotesJson(legacyJson)
        assertEquals(1, parsed.size)
        assertEquals("legacy_note_1", parsed[0].id)
        assertEquals(-1L, parsed[0].timestampMs)

        val file = File(tempFolder.root, "legacy_review_notes.json")
        file.writeText(legacyJson, Charsets.UTF_8)
        val loaded = ShotReviewNoteStore(file).getNotesForProject("proj_legacy")
        assertEquals(1, loaded.size)
        assertEquals("旧版数据无时间码字段", loaded[0].comment)
        assertEquals(-1L, loaded[0].timestampMs)
    }
}
