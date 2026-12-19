package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNoteStore
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Wave6PreflightAndReviewNoteTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val checker = ProductionPreflightChecker(OkHttpClient())

    private fun readyImageConfig() = ImageModelConfig(
        providerType = ImageProviderType.OPENAI_COMPAT,
        baseUrl = "https://api.example.com/v1",
        apiKey = "sk-image-ready"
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
    fun missingImageSlotBlocksProductionEvenWhenLegacyImageConfigIsReady() = runTest {
        val profile = AgentModelProfile("test", "导演", AgentProviderKind.OPENAI_COMPATIBLE, "https://example.org", "model", "alias")
        val report = checker.runPreflightCheck(readyImageConfig(), readyImageHostConfig(), readyLlmConfig(),
            probeRemote = false, agentSlots = PreflightAgentSlots(director = PreflightProfile(profile, true)))
        assertFalse(report.readyForCloudProduction)
        assertEquals(PreflightStatus.ERROR, report.items.single { it.stage == AgentModelSlot.IMAGE.label }.status)
    }

    @Test
    fun `missing director blocks cloud generation while vision remains optional`() = runTest {
        val profile = AgentModelProfile("test", "主编", AgentProviderKind.GEMINI, "https://example.org", "model", "alias")
        suspend fun report(director: PreflightProfile?) = checker.runPreflightCheck(
            readyImageConfig(), readyImageHostConfig(), readyLlmConfig(), probeRemote = false,
            agentSlots = PreflightAgentSlots(director = director, image = PreflightProfile(profile.copy(providerKind = AgentProviderKind.OPENAI_COMPATIBLE), true))
        )
        assertFalse(report(null).readyForCloudProduction)
        assertFalse(report(PreflightProfile(profile, false)).readyForCloudProduction)
        val configured = report(PreflightProfile(profile, true))
        assertTrue(configured.readyForCloudProduction)
        assertEquals(PreflightStatus.WARN, configured.items.single { it.stage == AgentModelSlot.VISION.label }.status)
    }

    @Test
    fun `Wanx preflight skips unsupported models endpoint`() = runTest {
        val client = OkHttpClient.Builder().addInterceptor { throw AssertionError("Unexpected request") }.build()
        val report = ProductionPreflightChecker(client).runPreflightCheck(
            readyImageConfig().copy(providerType = ImageProviderType.DASHSCOPE_WANX_IMG),
            readyImageHostConfig(), readyLlmConfig().copy(apiKey = ""), probeRemote = true
        )
        assertEquals(PreflightStatus.READY, report.items.single { it.stage == ProductionPreflightChecker.STAGE_IMAGE }.status)
    }

    @Test
    fun `comic ratios survive project normalization`() {
        for (ratio in listOf("3:4", "4:3", "1:1", "9:16", "16:9", "21:9")) {
            assertEquals(ratio, ComicAspectRatio.fromRatio(ratio).ratio)
        }
    }

    @Test
    fun `runPreflightCheck does not block or deduct score based on prompt content`() = runTest {
        val baseline = checker.runPreflightCheck(
            imageConfig = readyImageConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false
        )
        assertTrue(baseline.readyForCloudProduction)
        assertEquals(3, baseline.items.size)

        val riskyShots = listOf(
            sampleShot(
                id = "shot_risk_1",
                shotIndex = 1,
                visualPrompt = "古战场特写，鲜血四溅，尸横遍野的血腥画面"
            )
        )
        val report = checker.runPreflightCheck(
            imageConfig = readyImageConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            shots = riskyShots
        )

        val safetyItem = report.items.firstOrNull { it.stage == ProductionPreflightChecker.STAGE_PROMPT_SAFETY }
        assertTrue(safetyItem != null)
        assertEquals(PreflightStatus.READY, safetyItem!!.status)
        assertTrue(report.readyForCloudProduction)
        assertEquals(baseline.overallScore, report.overallScore)
    }

    @Test
    fun `runPreflightCheck warns about length without blocking or modifying prompt`() = runTest {
        val baseline = checker.runPreflightCheck(
            imageConfig = readyImageConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false
        )
        val prompt = "画面".repeat(500)
        val shot = sampleShot("shot_long", 1, prompt)

        val report = checker.runPreflightCheck(
            imageConfig = readyImageConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            shots = listOf(shot)
        )

        val lengthItem = report.items.single { it.stage == ProductionPreflightChecker.STAGE_PROMPT_SAFETY }
        assertEquals(PreflightStatus.WARN, lengthItem.status)
        assertTrue(report.readyForCloudProduction)
        assertTrue(report.overallScore < baseline.overallScore)
        assertEquals(prompt, shot.visualPrompt)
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
            imageConfig = readyImageConfig(),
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
    fun `runPreflightCheck reports historical failures without blocking production`() = runTest {
        val healths = listOf(
            ProviderHealthStatus(
                providerId = readyImageConfig().providerType.id,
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
            imageConfig = readyImageConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            circuitBreakerHealths = healths
        )

        val circuitWarnItem = report.items.firstOrNull {
            it.stage == ProductionPreflightChecker.STAGE_CIRCUIT && it.status == PreflightStatus.WARN
        }
        assertTrue(circuitWarnItem != null)
        assertTrue(circuitWarnItem!!.providerName.contains(readyImageConfig().providerType.id))
        assertTrue(circuitWarnItem.actionHint.contains("可直接重试"))
        assertFalse(circuitWarnItem.detail.contains("45s"))
        assertTrue(circuitWarnItem.detail.contains("HTTP 429 rate limit"))
        assertTrue(report.readyForCloudProduction)
    }

    @Test
    fun `runPreflightCheck keeps historical failures as warnings alongside length warning`() = runTest {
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
            imageConfig = readyImageConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            circuitBreakerHealths = nonOpenHealths
        )
        assertEquals(4, cleanReport.items.size)
        assertTrue(cleanReport.readyForCloudProduction)

        val combinedReport = checker.runPreflightCheck(
            imageConfig = readyImageConfig(),
            imageHostConfig = readyImageHostConfig(),
            llmConfig = readyLlmConfig(),
            probeRemote = false,
            shots = listOf(
                sampleShot(
                    id = "shot_gore",
                    shotIndex = 2,
                    visualPrompt = "反派被斩首，血肉模糊的特写镜头".repeat(80)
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
                it.stage == ProductionPreflightChecker.STAGE_PROMPT_SAFETY && it.status == PreflightStatus.WARN
            }
        )
        assertTrue(
            combinedReport.items.any {
                it.stage == ProductionPreflightChecker.STAGE_CIRCUIT &&
                    it.status == PreflightStatus.WARN &&
                    it.providerName.contains("hailuo")
            }
        )
        assertTrue(combinedReport.readyForCloudProduction)
    }

    @Test
    fun `ShotReviewNoteStore persists and reloads across instances and export import`() = runBlocking {
        val file = File(tempFolder.root, "review_notes_roundtrip.json")
        val store = ShotReviewNoteStore(file)

        val noteDialogue = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_1",
            tag = ReviewIssueTag.DIALOGUE,
            comment = "台词气泡偏长"
        )
        val noteComposition = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_1",
            tag = ReviewIssueTag.COMPOSITION,
            comment = "起幅构图偏左"
        )
        val noteDefault = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_2",
            tag = ReviewIssueTag.ARTIFACT,
            comment = "画面边缘穿帮"
        )

        assertEquals(ReviewIssueTag.DIALOGUE, noteDialogue.tag)
        assertEquals(ReviewIssueTag.COMPOSITION, noteComposition.tag)
        assertEquals(ReviewIssueTag.ARTIFACT, noteDefault.tag)

        // Fresh store instance reading from disk
        val reloaded = ShotReviewNoteStore(file).loadAll().associateBy { it.id }
        assertEquals(3, reloaded.size)
        assertEquals("台词气泡偏长", reloaded.getValue(noteDialogue.id).comment)
        assertEquals("起幅构图偏左", reloaded.getValue(noteComposition.id).comment)
        assertEquals("画面边缘穿帮", reloaded.getValue(noteDefault.id).comment)

        // Export & import round-trip
        val exportedJson = store.exportProjectNotesJson("proj_1")
        assertNotNull(exportedJson)

        val targetStore = ShotReviewNoteStore(File(tempFolder.root, "imported_notes.json"))
        val importedCount = targetStore.mergeImportedNotesJson(exportedJson!!)
        assertEquals(3, importedCount)
        val importedById = targetStore.loadAll().associateBy { it.id }
        assertEquals(ReviewIssueTag.DIALOGUE, importedById.getValue(noteDialogue.id).tag)
        assertEquals(ReviewIssueTag.COMPOSITION, importedById.getValue(noteComposition.id).tag)
        assertEquals(ReviewIssueTag.ARTIFACT, importedById.getValue(noteDefault.id).tag)
    }

    @Test
    fun `ShotReviewNoteStore parses legacy JSON safely`() = runBlocking {
        val legacyJson = """
            [
              {
                "id": "legacy_note_1",
                "shotId": "shot_10",
                "episodeId": "ep_2",
                "projectId": "proj_legacy",
                "tagId": "outfit",
                "comment": "旧版数据兼容解析",
                "resolved": false,
                "createdAt": 1700000000000,
                "resolvedAt": 0
              }
            ]
        """.trimIndent()

        val parsed = ShotReviewNoteStore.parseNotesJson(legacyJson)
        assertEquals(1, parsed.size)
        assertEquals("legacy_note_1", parsed[0].id)
        assertEquals(ReviewIssueTag.OUTFIT, parsed[0].tag)

        val file = File(tempFolder.root, "legacy_review_notes.json")
        file.writeText(legacyJson, Charsets.UTF_8)
        val loaded = ShotReviewNoteStore(file).getNotesForProject("proj_legacy")
        assertEquals(1, loaded.size)
        assertEquals("旧版数据兼容解析", loaded[0].comment)
    }
}
