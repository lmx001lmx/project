package com.huangguo.drama.data

import android.content.Context
import android.content.ContextWrapper
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.data.local.*
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

class ShotModelRoutingTest {
    @get:Rule val temp = TemporaryFolder()
    private val png = "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEUlEQVR4nGP4z8DwH4QZYAwAR8oH+WdZbrcAAAAASUVORK5CYII="
    private val cipher = object : SecretCipher {
        override fun encrypt(plainText: String) = plainText.reversed()
        override fun decrypt(cipherText: String) = cipherText.reversed()
    }
    private val project = DramaProject("p", "雨", DramaGenre.DOMINEERING_CEO, "梗概", visualStyle = "画风")
    private val first = StoryboardShot("a", "ep", "p", 1, visualPrompt = "雨夜", dialogue = "对白")
    private val shots = ConcurrentHashMap(listOf(first, first.copy(id = "b", shotIndex = 2)).associateBy { it.id })
    private val dao = Proxy.newProxyInstance(DramaDao::class.java.classLoader, arrayOf(DramaDao::class.java)) { _, method, args ->
        when (method.name) {
            "getShot" -> shots[args[0]]?.toEntity()
            "getEpisodeShots" -> shots.values.map { it.toEntity() }
            "getProject" -> project.toEntity()
            "getCharacters" -> emptyList<CharacterAssetEntity>()
            "getEpisode" -> null
            "upsertShot" -> (args[0] as StoryboardShotEntity).toDomain().let { shots[it.id] = it }
            "invalidateEpisodeExport", "insertTaskLog" -> Unit
            else -> if (method.name.startsWith("observe")) emptyFlow<Any>() else error(method.name)
        }
    } as DramaDao

    private fun repository(slots: AgentModelSlotStore): DramaRepository {
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = temp.root
        }
        val store = SecureConfigStore(context, cipher).apply { bindAgentSlots(slots) }
        val http = HttpAdapterSupport(OkHttpClient())
        return DramaRepository(dao, store, LlmScriptGenerator(http), temp.root.resolve("exports"),
            ImageGenerationService(http, temp.root.resolve("keyframes")))
    }

    private suspend fun profiles(server: MockWebServer): AgentModelSlotStore {
        val slots = AgentModelSlotStore(temp.root, cipher)
        val gpt = AgentModelProfile("gpt", "默认绘图", AgentProviderKind.OPENAI_COMPATIBLE,
            server.url("/gpt/v1").toString(), "gpt-image-2", "gpt-key", imageMagpieMode = true,
            imageMaxReferenceImages = 6, imageSize = "1024x1536")
        slots.upsertProfile(gpt, "test-gpt")
        slots.assignSlot(AgentModelSlot.IMAGE, gpt.id)
        slots.upsertProfile(gpt.copy(id = "ark", name = "方舟", baseUrl = server.url("/ark/v1").toString(),
            modelName = "doubao-seedream-5-5-261028", apiKeyAlias = "ark-key", imageSize = "2K",
            imageMaxReferenceImages = 1, maxConcurrency = 1, maxConsecutiveFailures = 2), "test-ark")
        return slots
    }

    @Test fun mixedBatchSendsEachModelItsOwnCredentialsAndKeepsManualInputs() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val repo = repository(slots)
            val base = temp.newFile("base.png").apply { writeBytes(Base64.getDecoder().decode(png)) }
            val shot = first.copy(keyframeLocalPath = base.absolutePath)
            shots[shot.id] = shot
            val preview = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            assertEquals(6, preview.referenceLimit)
            val input = ShotImageSettings("图1 雨夜", "旧负向", listOf(base.absolutePath), false)
            repo.saveShotImageSettings(preview, input).getOrThrow()
            val saved = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.selectShotImageProfile(shot, "ark").getOrThrow()
            assertTrue(repo.saveShotImageSettings(saved, saved.settings).isFailure)
            val reopened = repository(AgentModelSlotStore(temp.root, cipher))
            val selected = reopened.previewCompiledShotPrompt("p", "a").getOrThrow()
            assertEquals(saved.settings.copy(profileId = "ark"), selected.settings)
            assertEquals(1, selected.referenceLimit)
            assertTrue(selected.directUpload)
            assertEquals(shot, shots["a"])
            assertEquals("", reopened.shotImageProfileId(shots.getValue("b")))
            assertEquals("gpt", slots.resolveProfile(AgentModelSlot.IMAGE)?.id)
            val manifest = temp.root.walk().single { it.name == "settings.json" }.readText()
            assertFalse(manifest.contains("test-ark") || manifest.contains("ark-key") || manifest.contains("http"))
            assertEquals(0, server.requestCount)
            repeat(2) { server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$png"}]}""")) }
            val result = reopened.batchGenerateShotKeyframes(listOf("a", "b"))
            assertEquals(result.lastError?.stackTraceToString(), 2, result.successCount)
            assertEquals(2, result.failureThreshold)
            assertEquals(2, server.requestCount)
            val requests = List(2) { server.takeRequest() }.associateBy { it.path }
            val ark = requests.getValue("/ark/v1/images/edits")
            assertEquals("Bearer test-ark", ark.getHeader("Authorization"))
            val body = ark.body.readUtf8()
            assertTrue(body.contains("图1 雨夜") && body.contains(selected.modelName) && body.contains("name=\"image\""))
            val gpt = requests.getValue("/gpt/v1/images/generations")
            assertEquals("Bearer test-gpt", gpt.getHeader("Authorization"))
            assertTrue(gpt.body.readUtf8().contains("gpt-image-2"))
            val ledger = reopened.readActualCostLedgerEntries().associateBy { it.shotId }
            assertEquals(selected.modelName, ledger.getValue("a").modelName)
            assertEquals("gpt-image-2", ledger.getValue("b").modelName)
            assertEquals(1, ledger.getValue("a").imageRequest?.referenceCount)
            // The 2K preset is converted to pixels at the project's 3:4 aspect ratio.
            assertTrue(body.contains("1776x2368"))
            assertEquals("1776x2368", ledger.getValue("a").imageRequest?.size)
        }
    }

    @Test fun agentRequiresTheApprovedRouteAndCannotSwitchDuringGeneration() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val repo = repository(slots)
            val default = repo.configStore.getImageConfig()
            repo.selectShotImageProfile(first, "ark").getOrThrow()
            val oldPlan = MediaGenerationPlan(listOf(first), default) {}
            withContext(oldPlan) {
                assertTrue(repo.generateShotKeyframe("a").exceptionOrNull()?.message.orEmpty().contains("模型已变化"))
            }
            assertEquals(0, server.requestCount)
            val selected = default.copy(baseUrl = server.url("/ark/v1").toString(), modelName = "doubao-seedream-5-5-261028",
                apiKey = "test-ark", size = "2K", maxReferenceImages = 1, maxConcurrency = 1,
                maxConsecutiveFailures = 2, rpmBucketKey = "ark")
            var checked = false
            val approved = MediaGenerationPlan(listOf(first), default, shotImages = mapOf("a" to selected)) {
                assertTrue(repo.selectShotImageProfile(first, "").isFailure)
                checked = true
            }
            server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$png"}]}"""))
            withContext(approved) { repo.generateShotKeyframe("a").getOrThrow() }
            assertTrue(checked)
            assertEquals(1, server.requestCount)
            assertEquals("/ark/v1/images/generations", server.takeRequest().path)
            assertEquals("ark", repo.shotImageProfileId(first))
        }
    }

    @Test fun smallerLimitPreservesReferencesAndBlocksSubmissionUntilResolved() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val ark = slots.registryState.value.profiles.single { it.id == "ark" }
            slots.upsertProfile(ark.copy(imageMaxReferenceImages = 0))
            slots.upsertProfile(ark.copy(id = "text", providerKind = AgentProviderKind.GEMINI, apiKeyAlias = "text-key"), "test-text")
            val repo = repository(slots)
            val choices = repo.configStore.shotImageModels.first()
            assertFalse(choices.any { it.id == "text" })
            assertTrue(repo.selectShotImageProfile(first, "text").isFailure)
            val base = temp.newFile("base.png").apply { writeBytes(Base64.getDecoder().decode(png)) }
            val shot = first.copy(keyframeLocalPath = base.absolutePath)
            shots["a"] = shot
            val preview = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.saveShotImageSettings(preview, ShotImageSettings(references = listOf(base.absolutePath))).getOrThrow()
            val before = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            assertTrue(repo.selectShotImageProfile(shot, "ark").getOrThrow().contains("0 张"))
            assertEquals(0, repo.previewCompiledShotPrompt("p", "a").getOrThrow().referenceLimit)
            assertTrue(repo.generateShotKeyframe("a").exceptionOrNull()?.message.orEmpty().contains("上限"))
            repo.selectShotImageProfile(shot, "").getOrThrow()
            assertEquals(before.settings, repo.previewCompiledShotPrompt("p", "a").getOrThrow().settings)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun missingKeysDeletedProfilesAndLocksNeverRedirectToDefault() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val repo = repository(slots)
            repo.selectShotImageProfile(first, "ark").getOrThrow()
            slots.deleteApiKey("ark-key")
            assertFalse(repo.configStore.shotImageModels.first().single { it.id == "ark" }.configured)
            assertTrue(repo.generateShotKeyframe("a").isFailure)
            slots.deleteProfile("ark")
            assertTrue(repo.generateShotKeyframe("a").isFailure)
            assertTrue(repo.selectShotImageProfile(first, "ark").isFailure)
            repo.setChapterShotsLocked("ep", shots.keys, true)
            assertTrue(repo.selectShotImageProfile(first, "").isFailure)
            repo.setChapterShotsLocked("ep", shots.keys, false)
            val busy = first.copy(status = ShotStatus.POLLING)
            shots["a"] = busy
            assertTrue(repo.selectShotImageProfile(first, "").isFailure)
            assertTrue(repo.selectShotImageProfile(busy, "").isFailure)
            assertEquals("ark", repo.shotImageProfileId(first))
            shots["a"] = first
            repo.selectShotImageProfile(first, "").getOrThrow()
            assertEquals("gpt-image-2", repo.previewCompiledShotPrompt("p", "a").getOrThrow().modelName)
            slots.upsertProfile(slots.resolveProfile(AgentModelSlot.IMAGE)!!.copy(modelName = "group/t"))
            assertEquals("group/t", repo.previewCompiledShotPrompt("p", "a").getOrThrow().modelName)
            assertEquals(0, server.requestCount)
        }
    }
}
