package com.huangguo.drama.data

import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class Wave3PipelineAndArchiveTest {

    private lateinit var tempDir: File

    private val testJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val sampleProject = DramaProject(
        id = "proj_wave3_01",
        title = "长安暗夜行",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "跨集服化道与归档迁移联调测试项目",
        visualStyle = "电影级真人写实质感，冷青暖金暗调布光",
        aspectRatio = "16:9"
    )

    private val sampleCharacter = CharacterAsset(
        id = "char_wave3_01",
        projectId = sampleProject.id,
        name = "沈砚",
        roleTag = "男主",
        appearancePrompt = "剑眉冷目，微湿束发",
        wardrobePrompt = "玄色织金暗纹长袍"
    )

    private val sampleScene = SceneAsset(
        id = "scene_wave3_01",
        projectId = sampleProject.id,
        name = "朱雀长街雨夜",
        environmentPrompt = "青石板积水倒映灯笼火光",
        lightingStyle = "冷青雨雾与暖金灯火对比"
    )

    private val sampleShot = StoryboardShot(
        id = "shot_wave3_01",
        episodeId = "ep_wave3_01",
        projectId = sampleProject.id,
        shotIndex = 1,
        scale = ShotScale.CU,
        cameraMovement = CameraMovement.PUSH_IN,
        characterIds = listOf(sampleCharacter.id),
        sceneId = sampleScene.id,
        visualPrompt = "沈砚持灯缓步穿过雨巷，回眸凝视暗处",
        dialogue = "玉佩既已碎裂，便再无回头路。",
        emotionMood = "肃杀凝重",
        durationSeconds = 5
    )

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("wave3_pipeline_archive_test_").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // ==================== 1. PromptCompiler 连续性指令注入 ====================

    @Test
    fun `buildContinuityConstraintHint returns empty for blank directives and normalizes multiline input`() {
        assertEquals("", PromptCompiler.buildContinuityConstraintHint(""))
        assertEquals("", PromptCompiler.buildContinuityConstraintHint("   \n\t  "))

        val hint = PromptCompiler.buildContinuityConstraintHint(
            """
            沈砚左袖带血渍与裂口
            
            腰间玄铁玉佩保持缺角状态
            """.trimIndent()
        )
        assertTrue(hint.startsWith("跨集服化道与状态连续性约束："))
        assertTrue(hint.contains("沈砚左袖带血渍与裂口；腰间玄铁玉佩保持缺角状态"))
        assertFalse(hint.contains("\n"))
    }

    @Test
    fun `compile prompts with blank continuityDirectives are zero-intrusion identical to baseline`() {
        val baselineCn = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene
        )
        val blankCn = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene,
            continuityDirectives = "   "
        )
        assertEquals(baselineCn, blankCn)

        val baselineRunway = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene
        )
        val blankRunway = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene,
            continuityDirectives = ""
        )
        assertEquals(baselineRunway, blankRunway)

        val baselineKeyframe = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene
        )
        val blankKeyframe = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene,
            continuityDirectives = ""
        )
        assertEquals(baselineKeyframe, blankKeyframe)
    }

    @Test
    fun `compile prompts inject continuity directives cleanly across Seedance Runway and Keyframe`() {
        val directives = "沈砚右手虎口包扎白纱布\n佩剑鞘尾铜环缺失"

        val compiledShot = PromptCompiler.compileShotPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene,
            continuityDirectives = directives
        )
        assertTrue(compiledShot.prompt.contains("【跨集连续性约束】"))
        assertTrue(compiledShot.prompt.contains("沈砚右手虎口包扎白纱布；佩剑鞘尾铜环缺失"))

        val runwayPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene,
            continuityDirectives = directives
        )
        assertTrue(runwayPrompt.contains("Cross-Episode Continuity Lock:"))
        assertTrue(runwayPrompt.contains("沈砚右手虎口包扎白纱布") && runwayPrompt.contains("佩剑鞘尾铜环缺失"))

        val keyframePrompt = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = sampleShot,
            characters = listOf(sampleCharacter),
            scene = sampleScene,
            continuityDirectives = directives
        )
        assertTrue(keyframePrompt.contains("跨集服化道与状态连续性约束：沈砚右手虎口包扎白纱布；佩剑鞘尾铜环缺失"))
    }

    // ==================== 2. ProductionPreflightChecker 连续性预警 ====================

    @Test
    fun `checkContinuityReadiness returns empty when no warnings and emits locatable WARN items on conflicts`() {
        val checker = ProductionPreflightChecker()
        val episodes = listOf(
            EpisodeEntity(
                id = "ep_wave3_01",
                projectId = sampleProject.id,
                episodeNumber = 1,
                title = "雨夜惊变",
                synopsis = "沈砚受伤",
                hookEnding = "玉佩碎裂",
                exportedVideoPath = "",
                exportedAt = 0L
            ),
            EpisodeEntity(
                id = "ep_wave3_02",
                projectId = sampleProject.id,
                episodeNumber = 2,
                title = "暗巷追凶",
                synopsis = "追踪幕后黑手",
                hookEnding = "密信现身",
                exportedVideoPath = "",
                exportedAt = 0L
            )
        )

        assertTrue(checker.checkContinuityReadiness(episodes, emptyList()).isEmpty())

        val issues = checker.checkContinuityReadiness(
            episodes = episodes,
            continuityWarnings = listOf(
                "ep_wave3_02" to "沈砚在上一集左手负伤包扎，本集服装状态未延续纱布描述",
                "玄铁玉佩" to "第1集已标记损毁，第2集仍作为完好道具出现"
            )
        )

        assertEquals(2, issues.size)
        assertTrue(issues.all { it.stage == ProductionPreflightChecker.STAGE_CONTINUITY })
        assertTrue(issues.all { it.status == PreflightStatus.WARN })

        val epIssue = issues[0]
        assertEquals("第2集《暗巷追凶》", epIssue.providerName)
        assertTrue(epIssue.detail.contains("第2集《暗巷追凶》"))
        assertTrue(epIssue.detail.contains("未延续纱布描述"))
        assertTrue(epIssue.actionHint.contains("连续性账本"))

        val propIssue = issues[1]
        assertEquals("玄铁玉佩", propIssue.providerName)
        assertTrue(propIssue.detail.contains("玄铁玉佩"))
        assertTrue(propIssue.detail.contains("完好道具"))
    }

    @Test
    fun `runPreflightCheck preserves existing signature and integrates optional continuity warnings`() = runTest {
        val checker = ProductionPreflightChecker()
        val baseReport = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.CUSTOM_MULTIPART, uploadUrl = ""),
            llmConfig = LlmModelConfig(apiKey = ""),
            probeRemote = false
        )
        assertEquals(6, baseReport.items.size)

        val epEntity = EpisodeEntity(
            id = "ep_wave3_02",
            projectId = sampleProject.id,
            episodeNumber = 2,
            title = "暗巷追凶",
            synopsis = "",
            hookEnding = "",
            exportedVideoPath = "",
            exportedAt = 0L
        )
        val reportWithContinuity = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED),
            imageHostConfig = ImageHostConfig(mode = ImageHostMode.CUSTOM_MULTIPART, uploadUrl = ""),
            llmConfig = LlmModelConfig(apiKey = ""),
            probeRemote = false,
            episodes = listOf(epEntity),
            continuityWarnings = listOf("ep_wave3_02" to "服装颜色与第1集结尾冲突")
        )
        assertEquals(7, reportWithContinuity.items.size)
        val continuityItem = reportWithContinuity.items.first {
            it.stage == ProductionPreflightChecker.STAGE_CONTINUITY
        }
        assertEquals(PreflightStatus.WARN, continuityItem.status)
        assertEquals("第2集《暗巷追凶》", continuityItem.providerName)
    }

    // ==================== 3. ProjectBackupManager Archive v2 Sidecar 迁移 ====================

    @Test
    fun `archive v2 exports and restores continuity prompt presets and bilingual subtitles with ID remapping`() {
        val ep1 = Episode(
            id = "ep_wave3_01",
            projectId = sampleProject.id,
            episodeNumber = 1,
            title = "第一集 雨夜惊变",
            synopsis = "风起长安"
        )
        val ep2 = Episode(
            id = "ep_wave3_02",
            projectId = sampleProject.id,
            episodeNumber = 2,
            title = "第二集 暗巷追凶",
            synopsis = "真相初现"
        )
        val shot2 = sampleShot.copy(
            id = "shot_wave3_02",
            episodeId = ep2.id,
            shotIndex = 1
        )

        val continuityJson = """
            {
              "projectId": "${sampleProject.id}",
              "entries": [
                {
                  "id": "cont_1",
                  "projectId": "${sampleProject.id}",
                  "episodeId": "${ep1.id}",
                  "characterId": "${sampleCharacter.id}",
                  "shotId": "${sampleShot.id}",
                  "category": "WARDROBE",
                  "description": "左袖裂口带血渍",
                  "active": true
                }
              ]
            }
        """.trimIndent()

        val promptPresetsJson = """
            [
              {
                "id": "preset_noir_rain",
                "name": "雨夜冷青电影光",
                "cameraPrompt": "35mm anamorphic push-in",
                "lightingPrompt": "teal-and-amber rain reflections"
              },
              {
                "id": "preset_candle_warm",
                "name": "烛火暖金特写",
                "cameraPrompt": "85mm shallow DOF",
                "lightingPrompt": "warm flickering candlelight"
              }
            ]
        """.trimIndent()

        val bilingualSubtitlesJson = """
            {
              "projectId": "${sampleProject.id}",
              "episodes": {
                "${ep1.id}": [
                  {
                    "shotId": "${sampleShot.id}",
                    "zh": "玉佩既已碎裂，便再无回头路。",
                    "en": "Once the jade pendant shatters, there is no turning back."
                  }
                ],
                "${ep2.id}": [
                  {
                    "shotId": "${shot2.id}",
                    "zh": "天亮之前必须找到线索。",
                    "en": "We must find the clue before dawn."
                  }
                ]
              }
            }
        """.trimIndent()

        val zipFile = File(tempDir, "wave3_archive_v2.zip")
        ProjectBackupManager.exportPortableArchiveZip(
            project = sampleProject,
            characters = listOf(sampleCharacter),
            scenes = listOf(sampleScene),
            episodes = listOf(ep1, ep2),
            shots = listOf(sampleShot, shot2),
            outputZipFile = zipFile,
            sidecar = SidecarExportBundle(
                continuityStateJson = continuityJson,
                promptPresetsJson = promptPresetsJson,
                bilingualSubtitlesJson = bilingualSubtitlesJson
            )
        )

        // Verify ZIP entries
        ZipFile(zipFile).use { zip ->
            val entryNames = zip.entries().asSequence().map { it.name }.toSet()
            assertTrue(entryNames.contains("sidecar/continuity_${sampleProject.id}.json"))
            assertTrue(entryNames.contains("sidecar/prompt_presets.json"))
            assertTrue(entryNames.contains("sidecar/bilingual_subtitles.json"))
        }

        // Import & verify ID remapping + file materialization
        val restoreDir = File(tempDir, "restored_device").apply { mkdirs() }
        val imported = ProjectBackupManager.importPortableArchiveZip(zipFile, restoreDir)

        val newProjectId = imported.project.id
        assertNotEquals(sampleProject.id, newProjectId)
        val newCharId = imported.characters.single().id
        val newEp1Id = imported.episodes.first { it.episodeNumber == 1 }.id
        val newEp2Id = imported.episodes.first { it.episodeNumber == 2 }.id
        val newShot1Id = imported.shots.first { it.episodeId == newEp1Id }.id
        val newShot2Id = imported.shots.first { it.episodeId == newEp2Id }.id

        // 1. Continuity JSON + continuity_<newProjectId>.json on disk
        val restoredContinuityJson = imported.sidecar.continuityStateJson
        assertNotNull(restoredContinuityJson)
        val continuityFile = imported.sidecar.continuityStateFile
        assertNotNull(continuityFile)
        assertTrue(continuityFile!!.exists())
        assertEquals("continuity_${newProjectId}.json", continuityFile.name)
        assertEquals(restoredContinuityJson, continuityFile.readText(Charsets.UTF_8))

        val continuityObj = testJson.parseToJsonElement(restoredContinuityJson!!).jsonObject
        assertEquals(newProjectId, continuityObj["projectId"]?.jsonPrimitive?.content)
        val contEntry = continuityObj["entries"]!!.jsonArray.single().jsonObject
        assertEquals(newProjectId, contEntry["projectId"]?.jsonPrimitive?.content)
        assertEquals(newEp1Id, contEntry["episodeId"]?.jsonPrimitive?.content)
        assertEquals(newCharId, contEntry["characterId"]?.jsonPrimitive?.content)
        assertEquals(newShot1Id, contEntry["shotId"]?.jsonPrimitive?.content)
        assertEquals("左袖裂口带血渍", contEntry["description"]?.jsonPrimitive?.content)

        // 2. Prompt presets JSON + deduplicated merge
        val restoredPresetsJson = imported.sidecar.promptPresetsJson
        assertNotNull(restoredPresetsJson)
        val existingPresetsJson = """
            [
              {
                "id": "preset_noir_rain",
                "name": "雨夜冷青电影光（本地已定制）",
                "cameraPrompt": "custom local camera"
              },
              {
                "id": "preset_local_only",
                "name": "本地独有预设",
                "cameraPrompt": "50mm handheld"
              }
            ]
        """.trimIndent()
        val mergedPresetsJson = ProjectBackupManager.mergePromptPresetsJson(
            existingJson = existingPresetsJson,
            importedJson = restoredPresetsJson
        )
        assertNotNull(mergedPresetsJson)
        val mergedArray = testJson.parseToJsonElement(mergedPresetsJson!!).jsonArray
        assertEquals(3, mergedArray.size)
        val mergedIds = mergedArray.map { it.jsonObject["id"]?.jsonPrimitive?.content }
        assertEquals(listOf("preset_noir_rain", "preset_local_only", "preset_candle_warm"), mergedIds)

        // 3. Bilingual subtitles JSON with remapped projectId / episodeId / shotId
        val restoredBilingualJson = imported.sidecar.bilingualSubtitlesJson
        assertNotNull(restoredBilingualJson)
        val bilingualObj = testJson.parseToJsonElement(restoredBilingualJson!!).jsonObject
        assertEquals(newProjectId, bilingualObj["projectId"]?.jsonPrimitive?.content)
        val epMap = bilingualObj["episodes"]!!.jsonObject
        assertFalse(epMap.containsKey(ep1.id))
        assertTrue(epMap.containsKey(newEp1Id))
        assertTrue(epMap.containsKey(newEp2Id))
        val ep1Sub = epMap[newEp1Id]!!.jsonArray.single().jsonObject
        assertEquals(newShot1Id, ep1Sub["shotId"]?.jsonPrimitive?.content)
        assertEquals("Once the jade pendant shatters, there is no turning back.", ep1Sub["en"]?.jsonPrimitive?.content)
        val ep2Sub = epMap[newEp2Id]!!.jsonArray.single().jsonObject
        assertEquals(newShot2Id, ep2Sub["shotId"]?.jsonPrimitive?.content)
    }

    @Test
    fun `archive v2 without wave3 sidecars remains 100 percent backward compatible`() {
        val ep1 = Episode(
            id = "ep_compat_01",
            projectId = sampleProject.id,
            episodeNumber = 1,
            title = "兼容测试集",
            synopsis = "无新 sidecar"
        )
        val zipFile = File(tempDir, "compat_archive_v2.zip")
        ProjectBackupManager.exportPortableArchiveZip(
            project = sampleProject,
            characters = listOf(sampleCharacter),
            scenes = listOf(sampleScene),
            episodes = listOf(ep1),
            shots = listOf(sampleShot.copy(episodeId = ep1.id)),
            outputZipFile = zipFile,
            sidecar = null
        )

        val restoreDir = File(tempDir, "compat_restore").apply { mkdirs() }
        val imported = ProjectBackupManager.importPortableArchiveZip(zipFile, restoreDir)

        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, imported.archiveVersion)
        assertNull(imported.sidecar.continuityStateJson)
        assertNull(imported.sidecar.continuityStateFile)
        assertNull(imported.sidecar.promptPresetsJson)
        assertNull(imported.sidecar.bilingualSubtitlesJson)
        assertTrue(imported.sidecar.isEmpty())
    }
}
