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
import com.huangguo.drama.ui.workbench.buildStudioWave8Actions
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
            "getEpisodeShots" -> shots.values.filter { it.episodeId == args[0] }.sortedBy { it.shotIndex }.map { it.toEntity() }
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

    @Test fun ambiguousProfilesRequireAnIdForBothProjectAndPanelRoutes() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val main = checkNotNull(slots.resolveProfile(AgentModelSlot.IMAGE))
            val backup = main.copy(id = "backup", name = "备用", baseUrl = server.url("/backup/v1").toString(),
                modelName = "relay/agnes", apiKeyAlias = "backup-key")
            slots.upsertProfile(backup, "test-backup")
            slots.upsertProfile(backup.copy(id = "second", name = "另一个", baseUrl = server.url("/second/v1").toString(),
                apiKeyAlias = "second-key"), "test-second")
            val repo = repository(slots)
            val primary = repo.resolveImageConfigForProject("p")
            suspend fun project(value: String) = repo.configStore.resolveImageConfigForProjectRouting(
                ProjectModelRoutingConfig(projectId = "p", imageModelName = value), primary)
            assertTrue(runCatching { project(backup.modelName) }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { repo.resolveImageConfigForPanelOverride(backup.modelName, primary) }
                .exceptionOrNull() is IllegalStateException)
            val selected = project(backup.id)
            assertEquals(backup.baseUrl, selected.baseUrl)
            assertEquals("test-backup", selected.apiKey)
            assertEquals(selected, repo.resolveImageConfigForPanelOverride(backup.name, primary))
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun projectProfileDrivesShotPreviewSaveAndGenerationUnlessTheShotOverridesIt() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val repo = repository(slots)
            repo.projectModelRoutingStore.saveRouting(ProjectModelRoutingConfig("p", imageModelName = "ark"))
            val preview = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            assertEquals("doubao-seedream-5-5-261028", preview.modelName)
            repo.saveShotImageSettings(preview, preview.settings.copy(textPrompt = "码头")).getOrThrow()
            server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$png"}]}"""))
            repo.generateShotKeyframe("a").getOrThrow()
            assertEquals("/ark/v1/images/generations", server.takeRequest().path)
            repo.selectShotImageProfile(shots.getValue("a"), "gpt").getOrThrow()
            assertEquals("gpt-image-2", repo.previewCompiledShotPrompt("p", "a").getOrThrow().modelName)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun editorSavesTheAutomaticallySelectedFallbackAndCanRestoreThePrimaryRoute() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val primary = checkNotNull(slots.resolveProfile(AgentModelSlot.IMAGE))
            slots.upsertProfile(primary.copy(id = "backup", modelName = "provider/agnes", apiKeyAlias = "backup-key"), "test-backup")
            slots.assignSlot(AgentModelSlot.IMAGE_FALLBACK, "backup")
            val repo = repository(slots)
            val preview = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            val changed = preview.settings.copy(wardrobeState = WardrobeDishevelment.OUTERWEAR_REMOVED)
            repo.saveShotImageSettings(preview, changed).getOrThrow()
            val automatic = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            assertEquals("provider/agnes", automatic.modelName)
            repo.saveShotImageSettings(automatic, automatic.settings.copy(textPrompt = "窗边")).getOrThrow()
            val edited = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.saveShotImageSettings(edited, edited.settings.copy(wardrobeState = WardrobeDishevelment.NEAT)).getOrThrow()
            assertEquals("gpt-image-2", repo.previewCompiledShotPrompt("p", "a").getOrThrow().modelName)
            assertEquals(0, server.requestCount)
        }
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
            assertEquals(selected.modelName, shots.getValue("a").modelName)
            assertEquals("gpt-image-2", shots.getValue("b").modelName)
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
                assertTrue(repo.selectChapterImageProfile("ep", shots.keys, emptySet(), "").isFailure)
                assertTrue(repo.setChapterImagePrompt("ep", shots.keys, emptySet(), "不可覆盖").isFailure)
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
            repo.saveShotImageSettings(preview, preview.settings.copy(references = listOf(base.absolutePath), mode = ShotImageMode.IMAGE_TO_IMAGE)).getOrThrow()
            val before = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            assertTrue(repo.selectShotImageProfile(shot, "ark").getOrThrow().contains("0 张"))
            assertEquals(0, repo.previewCompiledShotPrompt("p", "a").getOrThrow().referenceLimit)
            assertTrue(repo.generateShotKeyframe("a").exceptionOrNull()?.message.orEmpty().contains("上限"))
            repo.selectShotImageProfile(shot, "").getOrThrow()
            assertEquals(before.settings, repo.previewCompiledShotPrompt("p", "a").getOrThrow().settings)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun studioChapterPromptOnlyUpdatesMatchingModeAndRestoresIndependently() = runBlocking {
        MockWebServer().use { server ->
            val repo = repository(profiles(server))
            val base = temp.newFile("existing.png").apply { writeBytes(Base64.getDecoder().decode(png)) }
            shots["a"] = first.copy(keyframeLocalPath = base.absolutePath, status = ShotStatus.COMPLETED)
            shots["b"] = shots.getValue("b").copy(visualPrompt = "清晨的港口")
            shots["locked"] = first.copy(id = "locked", shotIndex = 3, keyframeLocalPath = base.absolutePath)
            shots["other"] = first.copy(id = "other", episodeId = "next", keyframeLocalPath = base.absolutePath)
            val originals = shots.toMap()
            val ids = setOf("a", "b", "locked")
            val locked = setOf("locked")
            repo.selectShotImageProfile(shots.getValue("a"), "ark").getOrThrow()
            val a = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.saveShotImageSettings(a, a.settings.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, prompt = "旧图生图", negativePrompt = "旧负向",
                references = listOf(base.absolutePath), includeAutomatic = true)).getOrThrow()
            val bInit = repo.previewCompiledShotPrompt("p", "b").getOrThrow()
            repo.saveShotImageSettings(bInit, bInit.settings.copy(mode = ShotImageMode.TEXT_TO_IMAGE, textPrompt = "旧文生图", textNegativePrompt = "")).getOrThrow()
            for (id in listOf("locked", "other")) {
                val preview = repo.previewCompiledShotPrompt("p", id).getOrThrow()
                repo.saveShotImageSettings(preview, preview.settings.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, prompt = "原文 $id", references = listOf(base.absolutePath))).getOrThrow()
            }
            repo.batchSetShotsLocked(locked, true)
            val before = originals.keys.associateWith { repo.previewCompiledShotPrompt("p", it).getOrThrow() }
            val apply = checkNotNull(buildStudioWave8Actions(repo, { shots.values.toList() }, {}, {}).onSetChapterImagePrompt)
            val i2iText = "  请保持构图\n  水彩上色  "
            val t2iText = "  纯文生图统一描述  "
            // Applying image-to-image prompt touches ONLY unlocked I2I shot `a`, never T2I shot `b`.
            assertEquals(1, apply("ep", ids, locked, i2iText, before.getValue("a"), ShotImageMode.IMAGE_TO_IMAGE).getOrThrow())
            val reopened = repository(AgentModelSlotStore(temp.root, cipher))
            assertEquals(i2iText, reopened.previewCompiledShotPrompt("p", "a").getOrThrow().positivePrompt)
            assertEquals("旧文生图", reopened.previewCompiledShotPrompt("p", "b").getOrThrow().positivePrompt)
            assertEquals("原文 locked", reopened.previewCompiledShotPrompt("p", "locked").getOrThrow().positivePrompt)
            assertEquals("原文 other", reopened.previewCompiledShotPrompt("p", "other").getOrThrow().positivePrompt)
            // Applying text-to-image prompt touches ONLY unlocked T2I shot `b`, never I2I shot `a`.
            assertEquals(1, apply("ep", ids, locked, t2iText, before.getValue("b"), ShotImageMode.TEXT_TO_IMAGE).getOrThrow())
            assertEquals(i2iText, reopened.previewCompiledShotPrompt("p", "a").getOrThrow().positivePrompt)
            assertEquals(t2iText, reopened.previewCompiledShotPrompt("p", "b").getOrThrow().positivePrompt)
            // Restoring I2I automatic leaves T2I shot `b` intact.
            assertEquals(1, apply("ep", ids, locked, null, null, ShotImageMode.IMAGE_TO_IMAGE).getOrThrow())
            assertEquals(before.getValue("a").automaticPrompt, repo.previewCompiledShotPrompt("p", "a").getOrThrow().positivePrompt)
            assertEquals(t2iText, repo.previewCompiledShotPrompt("p", "b").getOrThrow().positivePrompt)
            assertEquals(1, apply("ep", ids, locked, null, null, ShotImageMode.TEXT_TO_IMAGE).getOrThrow())
            assertEquals(before.getValue("b").automaticPrompt, repo.previewCompiledShotPrompt("p", "b").getOrThrow().positivePrompt)
            assertEquals(originals, shots)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun chapterPromptAndModeSwitchKeepTextAndImageRequestsStrictlySeparated() = runBlocking {
        MockWebServer().use { server ->
            val repo = repository(profiles(server))
            repo.updateProjectStyleControls("p", moodboardUrl = server.url("/style.png").toString())
            val base = temp.newFile("base.png").apply { writeBytes(Base64.getDecoder().decode(png)) }
            shots["a"] = first.copy(keyframeLocalPath = base.absolutePath)
            repo.selectShotImageProfile(shots.getValue("a"), "ark").getOrThrow()
            val preview = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            val draft = preview.settings.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, references = listOf(base.absolutePath), negativePrompt = "本镜负向")
            val i2iText = "  雨夜\n  原样保留空格  "
            repo.saveShotImageSettings(preview, draft).getOrThrow()
            val afterA = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.setChapterImagePrompt("ep", shots.keys, emptySet(), i2iText, afterA, ShotImageMode.IMAGE_TO_IMAGE).getOrThrow()
            val b = repo.previewCompiledShotPrompt("p", "b").getOrThrow()
            assertEquals(ShotImageMode.TEXT_TO_IMAGE, b.mode)
            assertNull(b.settings.prompt)
            assertNull(b.settings.textPrompt)
            assertEquals(b.automaticPrompt, b.positivePrompt)
            assertEquals(0, server.requestCount)
            repeat(2) { server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$png"}]}""")) }
            val batch = repo.batchGenerateShotKeyframes(listOf("a", "b"))
            assertEquals(batch.lastError?.stackTraceToString(), 2, batch.successCount)
            assertEquals(2, server.requestCount)
            val requests = List(2) { server.takeRequest() }.associateBy { it.path }
            val multipart = requests.getValue("/ark/v1/images/edits").body.readUtf8()
            assertEquals(i2iText, multipart.substringAfter("name=\"prompt\"").substringAfter("\r\n\r\n").substringBefore("\r\n--"))
            assertTrue(multipart.contains("name=\"image\""))
            assertFalse(multipart.contains("name=\"image[]\""))
            val json = Json.parseToJsonElement(requests.getValue("/gpt/v1/images/generations").body.readUtf8()).jsonObject
            assertEquals(b.automaticPrompt, json.getValue("prompt").jsonPrimitive.content)
            assertFalse(json.containsKey("image"))
            // Switching `a` back to T2I sends 0 images and its automatic prompt while keeping I2I drafts intact.
            repo.selectShotImageMode(shots.getValue("a"), ShotImageMode.TEXT_TO_IMAGE).getOrThrow()
            server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$png"}]}"""))
            repo.generateShotKeyframe("a").getOrThrow()
            val t2iReq = server.takeRequest()
            assertEquals("/ark/v1/images/generations", t2iReq.path)
            val t2iJson = Json.parseToJsonElement(t2iReq.body.readUtf8()).jsonObject
            assertFalse(t2iJson.containsKey("image"))
            assertEquals(afterA.automaticPrompt, t2iJson.getValue("prompt").jsonPrimitive.content)
            assertEquals(afterA.settings.references, repo.previewCompiledShotPrompt("p", "a").getOrThrow().settings.references)
            assertEquals(i2iText, repo.previewCompiledShotPrompt("p", "a").getOrThrow().settings.prompt)
        }
    }

    @Test fun chapterPromptRejectsBlankStaleLockedAndBusyEditsWithoutPartialChanges() = runBlocking {
        MockWebServer().use { server ->
            val repo = repository(profiles(server))
            val ids = setOf("a", "b")
            val source = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.saveShotImageSettings(source, source.settings.copy(mode = ShotImageMode.TEXT_TO_IMAGE, textPrompt = "刚保存")).getOrThrow()
            assertTrue(repo.setChapterImagePrompt("ep", ids, emptySet(), "覆盖", source, ShotImageMode.TEXT_TO_IMAGE).isFailure)
            assertTrue(repo.setChapterImagePrompt("ep", ids, emptySet(), " \n", null, ShotImageMode.TEXT_TO_IMAGE).isFailure)
            assertTrue(repo.setChapterImagePrompt("ep", setOf("a"), emptySet(), null, null, ShotImageMode.TEXT_TO_IMAGE).isFailure)
            assertTrue(repo.setChapterImagePrompt("ep", ids, setOf("b"), null, null, ShotImageMode.TEXT_TO_IMAGE).isFailure)
            assertTrue(repo.setChapterImagePrompt("ep", ids, emptySet(), "图生图", null, ShotImageMode.IMAGE_TO_IMAGE).isFailure)
            repo.setChapterShotsLocked("ep", ids, true)
            assertTrue(repo.setChapterImagePrompt("ep", ids, ids, null, null, ShotImageMode.TEXT_TO_IMAGE).isFailure)
            repo.setChapterShotsLocked("ep", ids, false)
            shots["b"] = shots.getValue("b").copy(status = ShotStatus.POLLING)
            assertTrue(repo.setChapterImagePrompt("ep", ids, emptySet(), null, null, ShotImageMode.TEXT_TO_IMAGE).isFailure)
            assertEquals("刚保存", repo.previewCompiledShotPrompt("p", "a").getOrThrow().positivePrompt)
            assertNull(repo.previewCompiledShotPrompt("p", "b").getOrThrow().settings.textPrompt)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun chapterSelectionThroughStudioPreservesLockedAndOtherChaptersAndSupportsReset() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val repo = repository(slots)
            val ids = setOf("a", "b", "locked")
            val locked = setOf("locked")
            shots["locked"] = first.copy(id = "locked", shotIndex = 3)
            shots["other"] = first.copy(id = "other", episodeId = "next")
            repo.selectShotImageProfile(shots.getValue("locked"), "gpt").getOrThrow()
            repo.batchSetShotsLocked(locked, true)
            val base = temp.newFile("existing.png").apply { writeBytes(Base64.getDecoder().decode(png)) }
            val rendered = first.copy(keyframeLocalPath = base.absolutePath, status = ShotStatus.COMPLETED)
            shots["a"] = rendered
            shots["b"] = shots.getValue("b").copy(status = ShotStatus.FAILED)
            val preview = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.saveShotImageSettings(preview, ShotImageSettings("图1 雨夜", "旧负向", listOf(base.absolutePath), false)).getOrThrow()
            val before = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.selectShotImageProfile(shots.getValue("b"), "gpt").getOrThrow()
            val actions = checkNotNull(buildStudioWave8Actions(repo, { shots.values.toList() }, {}, {}).shotModels)
            val message = actions.selectChapter("ep", ids, locked, "ark", false).getOrThrow()
            assertTrue(message.contains("2 镜") && message.contains("跳过 1"))
            val reopened = repository(AgentModelSlotStore(temp.root, cipher))
            assertEquals(before.settings.copy(profileId = "ark"), reopened.previewCompiledShotPrompt("p", "a").getOrThrow().settings)
            assertEquals(rendered, shots["a"])
            assertEquals("ark", reopened.shotImageProfileId(shots.getValue("b")))
            assertEquals("gpt", reopened.shotImageProfileId(shots.getValue("locked")))
            assertEquals("", reopened.shotImageProfileId(shots.getValue("other")))
            assertEquals("gpt", slots.resolveProfile(AgentModelSlot.IMAGE)?.id)
            assertTrue(repo.saveShotImageSettings(before, before.settings).isFailure)
            actions.select(shots.getValue("b"), "gpt").getOrThrow()
            assertEquals("ark", actions.load(rendered).getOrThrow())
            actions.selectChapter("ep", ids, locked, "", false).getOrThrow()
            assertEquals(before.settings, repo.previewCompiledShotPrompt("p", "a").getOrThrow().settings)
            assertEquals("", actions.load(shots.getValue("b")).getOrThrow())
            assertEquals("gpt", actions.load(shots.getValue("locked")).getOrThrow())
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun chapterSelectionPreservesOnlyExplicitAgnesWithoutChangingLocks() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val profile = checkNotNull(slots.resolveProfile(AgentModelSlot.IMAGE))
            slots.upsertProfile(profile.copy(id = "custom", modelName = "provider/agnes", apiKeyAlias = "custom-key"), "test-custom")
            val repo = repository(slots)
            val actions = checkNotNull(buildStudioWave8Actions(repo, { shots.values.toList() }, {}, {}).shotModels)
            actions.select(first, "custom").getOrThrow()
            actions.select(shots.getValue("b"), "gpt").getOrThrow()
            assertTrue(actions.selectChapter("ep", shots.keys, setOf("a"), "ark", true).isFailure)
            val message = actions.selectChapter("ep", shots.keys, emptySet(), "ark", true).getOrThrow()
            assertTrue(message.contains("保留 1 个单镜 Agnes"))
            assertEquals("custom", actions.load(first).getOrThrow())
            assertEquals("ark", actions.load(shots.getValue("b")).getOrThrow())
            actions.selectChapter("ep", shots.keys, emptySet(), "", false).getOrThrow()
            assertEquals("", actions.load(first).getOrThrow())
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun chapterSelectionRejectsStaleFilteredBusyAndUnavailableTargetsBeforeChangingAnyShot() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val repo = repository(slots)
            val ids = setOf("a", "b")
            assertTrue(repo.selectChapterImageProfile("ep", setOf("a"), emptySet(), "ark").isFailure)
            assertTrue(repo.selectChapterImageProfile("ep", ids, setOf("a"), "ark").isFailure)
            repo.setChapterShotsLocked("ep", ids, true)
            assertTrue(repo.selectChapterImageProfile("ep", ids, ids, "ark").isFailure)
            repo.setChapterShotsLocked("ep", ids, false)
            val b = shots.getValue("b")
            shots["b"] = b.copy(status = ShotStatus.POLLING)
            assertTrue(repo.selectChapterImageProfile("ep", ids, emptySet(), "ark").isFailure)
            shots["b"] = b
            slots.deleteApiKey("ark-key")
            assertTrue(repo.selectChapterImageProfile("ep", ids, emptySet(), "ark").isFailure)
            assertEquals("", repo.shotImageProfileId(first))
            assertEquals("", repo.shotImageProfileId(b))
            repo.selectChapterImageProfile("ep", ids, emptySet(), "gpt").getOrThrow()
            assertEquals("gpt", repo.shotImageProfileId(first))
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun chapterModelIsUsedByBatchAndRetryWithoutDroppingExcessReferences() = runBlocking {
        MockWebServer().use { server ->
            val slots = profiles(server)
            val ark = slots.registryState.value.profiles.single { it.id == "ark" }
            slots.upsertProfile(ark.copy(imageMaxReferenceImages = 0))
            val repo = repository(slots)
            val base = temp.newFile("frame.png").apply { writeBytes(Base64.getDecoder().decode(png)) }
            shots["a"] = first.copy(keyframeLocalPath = base.absolutePath)
            val preview = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            repo.saveShotImageSettings(preview, ShotImageSettings(references = listOf(base.absolutePath))).getOrThrow()
            val message = repo.selectChapterImageProfile("ep", shots.keys, emptySet(), "ark").getOrThrow()
            assertTrue(message.contains("1 个图生图分镜的手选图超过 0 张"))
            assertEquals(0, server.requestCount)
            repeat(2) { server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$png"}]}""")) }
            val batch = repo.batchGenerateShotKeyframes(listOf("a", "b"))
            assertEquals(1, batch.successCount)
            assertEquals(1, batch.failureCount)
            assertEquals(1, server.requestCount)
            val blocked = repo.previewCompiledShotPrompt("p", "a").getOrThrow()
            assertEquals(1, blocked.settings.references.size)
            assertEquals(0, blocked.referenceLimit)
            repo.saveShotImageSettings(blocked, blocked.settings.copy(references = emptyList())).getOrThrow()
            assertEquals(1, repo.batchGenerateShotKeyframes(listOf("a")).successCount)
            assertEquals(2, server.requestCount)
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("/ark/v1/images/generations", request.path)
                assertTrue(request.body.readUtf8().contains(ark.modelName))
            }
        }
    }

    @Test fun chapterWriteFailureRestoresPreviouslyChangedShot() = runBlocking {
        MockWebServer().use { server ->
            val repo = repository(profiles(server))
            repo.selectShotImageProfile(first, "gpt").getOrThrow()
            val projectDir = temp.root.walk().single { it.name == "settings.json" }.parentFile!!.parentFile!!
            // A regular file in place of the second directory forces its atomic write to fail.
            val blocker = projectDir.resolve(java.util.UUID.nameUUIDFromBytes("b".toByteArray()).toString())
            assertTrue(blocker.createNewFile())
            assertTrue(repo.selectChapterImageProfile("ep", shots.keys, emptySet(), "ark").isFailure)
            assertEquals("gpt", repo.shotImageProfileId(first))
            assertTrue(repo.setChapterImagePrompt("ep", shots.keys, emptySet(), "整章", targetMode = ShotImageMode.TEXT_TO_IMAGE).isFailure)
            assertNull(repo.previewCompiledShotPrompt("p", "a").getOrThrow().settings.textPrompt)
            assertTrue(blocker.delete())
            repo.selectChapterImageProfile("ep", shots.keys, emptySet(), "ark").getOrThrow()
            assertEquals("ark", repo.shotImageProfileId(first))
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
