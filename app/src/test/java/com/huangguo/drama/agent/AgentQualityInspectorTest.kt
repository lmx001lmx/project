package com.huangguo.drama.agent

import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicPage
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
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

    @Test
    fun comicInspection_distinguishesFailedAndRunningPanels() {
        val store = ComicBookStore(tempFolder.root)
        val empty = ComicChapter("ch", "proj", 1, "序章")
        assertFalse(AgentQualityInspector.inspectComicChapter(empty, false, store).passed)
        val chapter = empty.copy(panels = listOf(
            ComicPanel("draft", 0, visualPrompt = "雨夜"),
            ComicPanel("failed", 1, visualPrompt = "路口", status = ComicPanelStatus.FAILED),
            ComicPanel("running", 2, visualPrompt = "归途", status = ComicPanelStatus.RENDERING)
        ))
        val report = AgentQualityInspector.inspectComicChapter(chapter, false, store)
        assertFalse(report.passed)
        assertEquals(0, report.score)
        assertEquals(listOf("draft", "failed", "running"), report.pendingPanelIds)
        assertEquals(listOf("failed"), report.failedShotIds)
        assertEquals(2, report.repairSuggestions.size)
        assertTrue(report.repairSuggestions.none { "running" in it })
    }

    @Test
    fun comicInspection_requiresCurrentExportAndCompleteLayout() {
        val store = ComicBookStore(tempFolder.root)
        val dir = store.exportsDir("proj", "ch")
        val image = File(dir, "page.png")
        val bitmap = java.awt.image.BufferedImage(128, 128, java.awt.image.BufferedImage.TYPE_INT_RGB)
        assertTrue(javax.imageio.ImageIO.write(bitmap, "png", image))
        val panel = ComicPanel("p", 0, visualPrompt = "远景", status = ComicPanelStatus.READY, imagePath = image.path)
        val chapter = ComicChapter("ch", "proj", 1, "序章", panels = listOf(panel), contentVersion = 2L,
            exportedVersion = 2L, exportedCoverPath = image.path)
        fun inspect(value: ComicChapter) = AgentQualityInspector.inspectComicChapter(value, false, store)
        assertTrue(inspect(chapter).passed)
        assertFalse(inspect(chapter).exportedComicValid)
        val alias = File(dir, "./page.png").path
        assertFalse(inspect(chapter.copy(exportedStripPaths = listOf(alias))).exportedComicValid)
        val strip = chapter.copy(exportedCoverPath = "", exportedStripPaths = listOf(image.path))
        assertEquals(image.path, inspect(strip).exportedComicPath)
        assertFalse(inspect(strip.copy(exportedVersion = 1L)).exportedComicValid)
        assertFalse(inspect(strip.copy(id = "other")).exportedComicValid)
        assertFalse(inspect(strip.copy(exportedStripPaths = listOf(image.path, alias))).exportedComicValid)
        val page = ComicPage(0, panelIds = listOf("p"), renderedPagePath = image.path)
        val manga = strip.copy(format = ComicFormat.MANGA_PAGE, pages = listOf(page), exportedStripPaths = emptyList())
        assertTrue(inspect(manga).exportedComicValid)
        val pdf = ComicExporter.exportImagesToPdf(listOf(image), File(dir, "book.pdf"))
        val book = manga.copy(exportedPdfPath = pdf.path)
        assertEquals(pdf.path, inspect(book).exportedComicPath)
        listOf(book.copy(truncated = true), book.copy(pages = listOf(page.copy(panelIds = listOf("other"))))).forEach {
            val report = inspect(it)
            assertFalse(report.passed)
            assertFalse(report.exportedComicValid)
            assertTrue(report.score < 100)
        }
    }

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
        logline = "暴雨夜断剑重逢。",
        visualStyle = "精致国漫厚涂质感",
        aspectRatio = "3:4"
    )

    private fun buildFullReadyRegistry(): Pair<AgentModelRegistryState, Set<String>> {
        val director = AgentModelProfile(
            id = "p_dir",
            name = "总脑模型",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelName = "gpt-4o",
            apiKeyAlias = "k_dir"
        )
        val script = AgentModelProfile(
            id = "p_scr",
            name = "编剧模型",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelName = "gpt-4o-mini",
            apiKeyAlias = "k_scr"
        )
        val image = AgentModelProfile(
            id = "p_img",
            name = "生图模型",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelName = "gpt-image-1",
            apiKeyAlias = "k_img"
        )
        val vision = AgentModelProfile(
            id = "p_vis",
            name = "视觉质检模型",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelName = "gpt-4o-mini",
            apiKeyAlias = "k_vis"
        )
        val registry = AgentModelRegistryState(
            profiles = listOf(director, script, image, vision),
            assignments = mapOf(
                AgentModelSlot.DIRECTOR to director.id,
                AgentModelSlot.SCRIPT to script.id,
                AgentModelSlot.IMAGE to image.id,
                AgentModelSlot.VISION to vision.id
            )
        )
        return registry to setOf("k_dir", "k_scr", "k_img", "k_vis")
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
        assertEquals(4, report.totalSlots)
        assertEquals(4, report.readySlotCount)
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
        assertEquals(4, report.totalSlots)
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
        val kf2 = writeValidMediaFile("kf2.png")

        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 1,
                visualPrompt = "暴雨中少年拔剑",
                dialogue = "今日谁也别想走！",
                status = ShotStatus.COMPLETED,
                keyframeLocalPath = kf1.absolutePath
            ),
            StoryboardShot(
                id = "shot_2",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 2,
                visualPrompt = "闪电劈落空镜",
                dialogue = "",
                status = ShotStatus.COMPLETED,
                keyframeLocalPath = kf2.absolutePath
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
        assertTrue(report.missingKeyframeShotIds.isEmpty())
        assertTrue(report.failedShotIds.isEmpty())
        assertTrue(report.issues.isEmpty())

        // Verify kotlinx.serialization round-trip
        val encoded = json.encodeToString(report)
        val decoded = json.decodeFromString<EpisodeQualityReport>(encoded)
        assertEquals(report, decoded)
    }

    @Test
    fun episodeQuality_missingKeyframeAndCorruptFiles_identifiesExactShotIds() {
        val tinyFile = tempFolder.newFile("tiny_keyframe.png").apply {
            writeBytes(ByteArray(256) { 1 })
        }
        val validKf = writeValidMediaFile("valid_kf.png")

        val nowMs = 1_700_000_000_000L
        val shots = listOf(
            // Missing keyframe
            StoryboardShot(
                id = "shot_missing",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 1,
                visualPrompt = "镜头一",
                dialogue = "台词一",
                status = ShotStatus.DRAFT
            ),
            // Tiny keyframe (< 1KB)
            StoryboardShot(
                id = "shot_corrupt",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 2,
                visualPrompt = "镜头二",
                dialogue = "台词二",
                status = ShotStatus.COMPLETED,
                keyframeLocalPath = tinyFile.absolutePath
            ),
            // Failed shot
            StoryboardShot(
                id = "shot_failed",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 3,
                visualPrompt = "镜头三",
                dialogue = "",
                status = ShotStatus.FAILED,
                errorMessage = "API 限流 429",
                keyframeLocalPath = validKf.absolutePath
            ),
            // Stuck shot (polling > 10 minutes)
            StoryboardShot(
                id = "shot_stuck",
                episodeId = "ep_01",
                projectId = "proj_01",
                shotIndex = 4,
                visualPrompt = "镜头四",
                dialogue = "",
                status = ShotStatus.POLLING,
                updatedAt = nowMs - (15L * 60L * 1000L),
                keyframeLocalPath = validKf.absolutePath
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
        assertEquals(listOf("shot_missing", "shot_corrupt"), report.missingKeyframeShotIds)
        assertEquals(listOf("shot_failed"), report.failedShotIds)

        assertTrue(report.issues.any { it.code == "SHOT_KEYFRAME_MISSING" && it.targetId == "shot_missing" })
        assertTrue(report.issues.any { it.code == "SHOT_KEYFRAME_INVALID" && it.targetId == "shot_corrupt" })
        assertTrue(report.issues.any { it.code == "SHOT_GENERATION_FAILED" && it.targetId == "shot_failed" })
        assertTrue(report.issues.any { it.code == "SHOT_STUCK_TIMEOUT" && it.targetId == "shot_stuck" })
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
                status = ShotStatus.COMPLETED,
                keyframeLocalPath = "/nonexistent/kf.png"
            )
        )

        val report = AgentQualityInspector.inspectEpisodeQuality(
            episode = buildSampleEpisode(),
            shots = shots,
            verifyLocalFiles = false
        )

        assertTrue(report.readyToAssemble)
        assertEquals(1, report.shotsWithKeyframe)
        assertTrue(report.issues.isEmpty())
    }
}
