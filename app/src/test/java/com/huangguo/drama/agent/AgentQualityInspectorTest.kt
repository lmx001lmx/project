package com.huangguo.drama.agent

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentQualityInspectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { encodeDefaults = true }

    private fun writeValidMediaFile(name: String, sizeBytes: Int = 2048): File {
        val file = tempFolder.newFile(name)
        val payload = ByteArray(sizeBytes) { index -> ((index % 200) + 33).toByte() }
        // Simulate binary MP4/PNG header bytes
        payload[0] = 0x00
        payload[1] = 0x00
        payload[2] = 0x00
        payload[3] = 0x18
        file.writeBytes(payload)
        return file
    }

    private fun writeHtmlErrorFile(name: String): File {
        val file = tempFolder.newFile(name)
        val html = buildString {
            append("<!DOCTYPE html><html><head><title>502 Bad Gateway</title></head><body>")
            repeat(60) { append("<p>Upstream gateway timeout error while fetching media asset.</p>") }
            append("</body></html>")
        }
        file.writeText(html, Charsets.UTF_8)
        assertTrue(file.length() > AgentQualityInspector.MIN_VALID_MEDIA_BYTES)
        return file
    }

    private fun buildSampleProject(title: String = "逆天剑尊"): DramaProject = DramaProject(
        id = "proj_01",
        title = title,
        genre = DramaGenre.XIANXIA_FANTASY,
        logline = "废柴少年觉醒剑骨，逆伐九重天。"
    )

    private fun buildFullReadyRegistry(): Pair<AgentModelRegistryState, Set<String>> {
        val profiles = listOf(
            AgentModelProfile(
                id = "p_director",
                name = "Gemini Director",
                providerKind = AgentProviderKind.GEMINI,
                baseUrl = "https://generativelanguage.googleapis.com",
                modelName = "gemini-2.5-pro",
                apiKeyAlias = "key_gemini"
            ),
            AgentModelProfile(
                id = "p_script",
                name = "Claude Script",
                providerKind = AgentProviderKind.ANTHROPIC,
                baseUrl = "https://api.anthropic.com",
                modelName = "claude-3-7-sonnet",
                apiKeyAlias = "key_claude"
            ),
            AgentModelProfile(
                id = "p_image",
                name = "Wanx Image",
                providerKind = AgentProviderKind.DASHSCOPE_WANX,
                baseUrl = "https://dashscope.aliyuncs.com",
                modelName = "wanx2.1-t2i-turbo",
                apiKeyAlias = "key_wanx"
            ),
            AgentModelProfile(
                id = "p_video",
                name = "Kling Video",
                providerKind = AgentProviderKind.KLING,
                baseUrl = "https://api.klingai.com",
                modelName = "kling-v2",
                apiKeyAlias = "key_kling"
            ),
            AgentModelProfile(
                id = "p_voice",
                name = "Local TTS",
                providerKind = AgentProviderKind.LOCAL_BUILTIN,
                baseUrl = "",
                modelName = "builtin-tts-v1",
                apiKeyAlias = ""
            ),
            AgentModelProfile(
                id = "p_vision",
                name = "Gemini Vision",
                providerKind = AgentProviderKind.GEMINI,
                baseUrl = "https://generativelanguage.googleapis.com",
                modelName = "gemini-2.5-flash",
                apiKeyAlias = "key_gemini"
            )
        )
        val registry = AgentModelRegistryState(
            profiles = profiles,
            assignments = mapOf(
                AgentModelSlot.DIRECTOR to "p_director",
                AgentModelSlot.SCRIPT to "p_script",
                AgentModelSlot.IMAGE to "p_image",
                AgentModelSlot.VIDEO to "p_video",
                AgentModelSlot.VOICE to "p_voice",
                AgentModelSlot.VISION to "p_vision"
            )
        )
        val keys = setOf("key_gemini", "key_claude", "key_wanx", "key_kling")
        return registry to keys
    }

    private fun buildSampleEpisode(): Episode = Episode(
        id = "ep_01",
        projectId = "proj_01",
        episodeNumber = 1,
        title = "第一集：雨夜断剑",
        synopsis = "主角在暴雨夜遭遇伏击。"
    )

    @Test
    fun preflight_allReady_passesWithZeroBlockersAndZeroWarnings() {
        val (registry, keys) = buildFullReadyRegistry()
        val portraitFile = writeValidMediaFile("char_hero.png")
        val sceneFile = writeValidMediaFile("scene_rain.png")

        val report = AgentQualityInspector.inspectProductionPreflight(
            registry = registry,
            configuredKeyAliases = keys,
            project = buildSampleProject(),
            characters = listOf(
                CharacterAsset(
                    id = "c1",
                    projectId = "proj_01",
                    name = "林尘",
                    roleTag = "男主",
                    appearancePrompt = "黑发玄衣青年",
                    wardrobePrompt = "玄色长袍",
                    referenceImageUrl = portraitFile.absolutePath
                )
            ),
            scenes = listOf(
                SceneAsset(
                    id = "s1",
                    projectId = "proj_01",
                    name = "暴雨古庙",
                    environmentPrompt = "倾盆大雨中的破败山神庙",
                    localImagePath = sceneFile.absolutePath
                )
            ),
            availableStorageMb = 2048L
        )

        assertTrue(report.ready)
        assertEquals(6, report.totalSlots)
        assertEquals(6, report.readySlotCount)
        assertTrue(report.issues.isEmpty())
        assertTrue(report.summary.contains("通过"))

        // Verify kotlinx.serialization round-trip
        val encoded = json.encodeToString(report)
        val decoded = json.decodeFromString<ProductionPreflightReport>(encoded)
        assertEquals(report, decoded)
    }

    @Test
    fun preflight_missingRequiredKeyAndUnboundRequiredSlot_blocksProduction() {
        val directorProfile = AgentModelProfile(
            id = "p_director",
            name = "Gemini Director",
            providerKind = AgentProviderKind.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com",
            modelName = "gemini-2.5-pro",
            apiKeyAlias = "missing_key_alias"
        )
        val registry = AgentModelRegistryState(
            profiles = listOf(directorProfile),
            assignments = mapOf(AgentModelSlot.DIRECTOR to "p_director")
        )

        val report = AgentQualityInspector.inspectProductionPreflight(
            registry = registry,
            configuredKeyAliases = emptySet(),
            project = buildSampleProject(),
            characters = emptyList(),
            scenes = emptyList(),
            availableStorageMb = 1024L
        )

        assertFalse(report.ready)
        assertEquals(0, report.readySlotCount)
        assertEquals(6, report.totalSlots)
        assertTrue(report.issues.any { it.severity == "BLOCKER" && it.code == "SLOT_KEY_MISSING" && it.targetId == "DIRECTOR" })
        assertTrue(report.issues.any { it.severity == "BLOCKER" && it.code == "SLOT_UNBOUND" && it.targetId == "SCRIPT" })
        assertTrue(report.issues.any { it.severity == "WARNING" && it.code == "OPTIONAL_SLOT_UNBOUND" && it.targetId == "IMAGE" })
        assertTrue(report.issues.any { it.severity == "INFO" && it.code == "OPTIONAL_SLOT_UNBOUND" && it.targetId == "VISION" })
    }

    @Test
    fun preflight_lowAndCriticalStorage_emitsWarningAndBlocker() {
        val (registry, keys) = buildFullReadyRegistry()

        val lowReport = AgentQualityInspector.inspectProductionPreflight(
            registry = registry,
            configuredKeyAliases = keys,
            project = buildSampleProject(),
            characters = emptyList(),
            scenes = emptyList(),
            availableStorageMb = 320L
        )
        assertTrue(lowReport.ready)
        assertTrue(lowReport.issues.any { it.severity == "WARNING" && it.code == "STORAGE_LOW" })

        val criticalReport = AgentQualityInspector.inspectProductionPreflight(
            registry = registry,
            configuredKeyAliases = keys,
            project = buildSampleProject(),
            characters = emptyList(),
            scenes = emptyList(),
            availableStorageMb = 120L
        )
        assertFalse(criticalReport.ready)
        assertTrue(criticalReport.issues.any { it.severity == "BLOCKER" && it.code == "STORAGE_CRITICAL" })
    }

    @Test
    fun preflight_missingAndCorruptPortraitsAndScenes_reportsActionableWarnings() {
        val (registry, keys) = buildFullReadyRegistry()
        val emptyFile = tempFolder.newFile("empty_portrait.png")
        val htmlSceneFile = writeHtmlErrorFile("bad_scene.png")

        val report = AgentQualityInspector.inspectProductionPreflight(
            registry = registry,
            configuredKeyAliases = keys,
            project = buildSampleProject(),
            characters = listOf(
                CharacterAsset(
                    id = "c_missing",
                    projectId = "proj_01",
                    name = "苏清雪",
                    roleTag = "女主",
                    appearancePrompt = "白衣清冷剑修",
                    wardrobePrompt = "素白道袍",
                    referenceImageUrl = ""
                ),
                CharacterAsset(
                    id = "c_empty",
                    projectId = "proj_01",
                    name = "墨渊",
                    roleTag = "反派",
                    appearancePrompt = "紫袍冷峻男子",
                    wardrobePrompt = "暗纹紫袍",
                    referenceImageUrl = emptyFile.absolutePath
                )
            ),
            scenes = listOf(
                SceneAsset(
                    id = "s_missing",
                    projectId = "proj_01",
                    name = "天剑宗大殿",
                    environmentPrompt = "云海之巅恢宏大殿",
                    localImagePath = ""
                ),
                SceneAsset(
                    id = "s_html",
                    projectId = "proj_01",
                    name = "幽冥渊",
                    environmentPrompt = "黑雾弥漫的悬崖深渊",
                    localImagePath = htmlSceneFile.absolutePath
                )
            ),
            availableStorageMb = 1000L
        )

        assertTrue(report.ready)
        val missingCharIssue = report.issues.firstOrNull { it.code == "CHARACTER_PORTRAIT_MISSING" && it.targetId == "c_missing" }
        assertTrue(missingCharIssue != null)
        assertTrue(missingCharIssue?.suggestedAction?.contains("generate_character_portraits") == true)

        assertTrue(report.issues.any { it.code == "CHARACTER_PORTRAIT_INVALID" && it.targetId == "c_empty" })
        assertTrue(report.issues.any { it.code == "SCENE_ANCHOR_MISSING" && it.targetId == "s_missing" })
        assertTrue(report.issues.any { it.code == "SCENE_ANCHOR_INVALID" && it.targetId == "s_html" })
    }

    @Test
    fun preflight_nullProject_blocksProduction() {
        val (registry, keys) = buildFullReadyRegistry()
        val report = AgentQualityInspector.inspectProductionPreflight(
            registry = registry,
            configuredKeyAliases = keys,
            project = null,
            characters = emptyList(),
            scenes = emptyList(),
            availableStorageMb = 1024L
        )
        assertFalse(report.ready)
        assertTrue(report.issues.any { it.severity == "BLOCKER" && it.code == "PROJECT_MISSING" })
    }

    @Test
    fun episodeQuality_emptyShots_returnsBlockerAndNotReady() {
        val report = AgentQualityInspector.inspectEpisodeQuality(
            episode = buildSampleEpisode(),
            shots = emptyList()
        )
        assertFalse(report.readyToAssemble)
        assertEquals(0, report.totalShots)
        assertTrue(report.issues.any { it.severity == "BLOCKER" && it.code == "EPISODE_NO_SHOTS" })
    }

    @Test
    fun episodeQuality_allShotsReady_returnsReadyToAssemble() {
        val kf1 = writeValidMediaFile("kf1.png")
        val vid1 = writeValidMediaFile("vid1.mp4", 8192)
        val aud1 = writeValidMediaFile("aud1.wav", 4096)
        val kf2 = writeValidMediaFile("kf2.png")
        val vid2 = writeValidMediaFile("vid2.mp4", 8192)

        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 1,
                visualPrompt = "暴雨中少年拔剑",
                dialogue = "今日谁也别想走！",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED,
                keyframeLocalPath = kf1.absolutePath,
                localVideoPath = vid1.absolutePath,
                localAudioPath = aud1.absolutePath
            ),
            StoryboardShot(
                id = "shot_2",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 2,
                visualPrompt = "闪电劈落空镜",
                dialogue = "",
                durationSeconds = 4,
                status = ShotStatus.COMPLETED,
                keyframeLocalPath = kf2.absolutePath,
                localVideoPath = vid2.absolutePath
            )
        )

        val report = AgentQualityInspector.inspectEpisodeQuality(
            episode = buildSampleEpisode(),
            shots = shots,
            verifyLocalFiles = true
        )

        assertTrue(report.readyToAssemble)
        assertEquals(2, report.totalShots)
        assertEquals(2, report.shotsWithKeyframe)
        assertEquals(2, report.shotsWithVideo)
        assertEquals(1, report.shotsWithAudio)
        assertTrue(report.missingKeyframeShotIds.isEmpty())
        assertTrue(report.missingVideoShotIds.isEmpty())
        assertTrue(report.failedShotIds.isEmpty())
        assertTrue(report.issues.isEmpty())

        // Verify kotlinx.serialization round-trip
        val encoded = json.encodeToString(report)
        val decoded = json.decodeFromString<EpisodeQualityReport>(encoded)
        assertEquals(report, decoded)
    }

    @Test
    fun episodeQuality_missingKeyframeVideoAndCorruptFiles_identifiesExactShotIds() {
        val tinyFile = tempFolder.newFile("tiny_keyframe.png").apply {
            writeBytes(ByteArray(256) { 1 })
        }
        val htmlVideoFile = writeHtmlErrorFile("error_video.mp4")
        val emptyAudioFile = tempFolder.newFile("empty_audio.wav")
        val validKf = writeValidMediaFile("valid_kf.png")
        val validVid = writeValidMediaFile("valid_vid.mp4", 4096)

        val nowMs = 1_700_000_000_000L
        val shots = listOf(
            // Missing keyframe & video & audio
            StoryboardShot(
                id = "shot_missing",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 1,
                visualPrompt = "镜头一",
                dialogue = "台词一",
                durationSeconds = 5,
                status = ShotStatus.DRAFT
            ),
            // Tiny keyframe (< 1KB), HTML error video, empty audio
            StoryboardShot(
                id = "shot_corrupt",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 2,
                visualPrompt = "镜头二",
                dialogue = "台词二",
                durationSeconds = 6,
                status = ShotStatus.COMPLETED,
                keyframeLocalPath = tinyFile.absolutePath,
                localVideoPath = htmlVideoFile.absolutePath,
                localAudioPath = emptyAudioFile.absolutePath
            ),
            // Failed shot with invalid duration (0s)
            StoryboardShot(
                id = "shot_failed",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 3,
                visualPrompt = "镜头三",
                dialogue = "",
                durationSeconds = 0,
                status = ShotStatus.FAILED,
                errorMessage = "API 限流 429",
                keyframeLocalPath = validKf.absolutePath
            ),
            // Stuck shot (polling > 10 minutes) with excessive duration (> 30s)
            StoryboardShot(
                id = "shot_stuck",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 4,
                visualPrompt = "镜头四",
                dialogue = "",
                durationSeconds = 45,
                status = ShotStatus.POLLING,
                updatedAt = nowMs - (15L * 60L * 1000L),
                keyframeLocalPath = validKf.absolutePath,
                localVideoPath = validVid.absolutePath
            )
        )

        val report = AgentQualityInspector.inspectEpisodeQuality(
            episode = buildSampleEpisode(),
            shots = shots,
            verifyLocalFiles = true,
            nowMs = nowMs
        )

        assertFalse(report.readyToAssemble)
        assertEquals(4, report.totalShots)
        assertEquals(2, report.shotsWithKeyframe)
        assertEquals(1, report.shotsWithVideo)
        assertEquals(0, report.shotsWithAudio)
        assertEquals(listOf("shot_missing", "shot_corrupt"), report.missingKeyframeShotIds)
        assertEquals(listOf("shot_missing", "shot_corrupt", "shot_failed"), report.missingVideoShotIds)
        assertEquals(listOf("shot_failed"), report.failedShotIds)

        assertTrue(report.issues.any { it.code == "SHOT_KEYFRAME_MISSING" && it.targetId == "shot_missing" })
        assertTrue(report.issues.any { it.code == "SHOT_VIDEO_MISSING" && it.targetId == "shot_missing" })
        assertTrue(report.issues.any { it.code == "SHOT_AUDIO_MISSING" && it.targetId == "shot_missing" })

        assertTrue(report.issues.any { it.code == "SHOT_KEYFRAME_INVALID" && it.targetId == "shot_corrupt" })
        assertTrue(report.issues.any { it.code == "SHOT_VIDEO_INVALID" && it.targetId == "shot_corrupt" })
        assertTrue(report.issues.any { it.code == "SHOT_AUDIO_INVALID" && it.targetId == "shot_corrupt" })

        assertTrue(report.issues.any { it.code == "SHOT_GENERATION_FAILED" && it.targetId == "shot_failed" })
        assertTrue(report.issues.any { it.code == "SHOT_DURATION_INVALID" && it.targetId == "shot_failed" })

        assertTrue(report.issues.any { it.code == "SHOT_STUCK_TIMEOUT" && it.targetId == "shot_stuck" })
        assertTrue(report.issues.any { it.code == "SHOT_DURATION_EXCESSIVE" && it.targetId == "shot_stuck" })
    }

    @Test
    fun episodeQuality_verifyLocalFilesFalse_trustsNonBlankPathsWithoutDiskCheck() {
        val shots = listOf(
            StoryboardShot(
                id = "shot_virtual",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 1,
                visualPrompt = "虚拟路径测试",
                dialogue = "测试台词",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED,
                keyframeLocalPath = "/nonexistent/kf.png",
                localVideoPath = "/nonexistent/vid.mp4",
                localAudioPath = "/nonexistent/aud.wav"
            )
        )

        val report = AgentQualityInspector.inspectEpisodeQuality(
            episode = buildSampleEpisode(),
            shots = shots,
            verifyLocalFiles = false
        )

        assertTrue(report.readyToAssemble)
        assertEquals(1, report.shotsWithKeyframe)
        assertEquals(1, report.shotsWithVideo)
        assertEquals(1, report.shotsWithAudio)
        assertTrue(report.issues.isEmpty())
    }
}
