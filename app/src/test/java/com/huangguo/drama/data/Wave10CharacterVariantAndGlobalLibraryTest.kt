package com.huangguo.drama.data

import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.CharacterVariantType
import com.huangguo.drama.data.local.CharacterVisualVariant
import com.huangguo.drama.data.local.GlobalActorAsset
import com.huangguo.drama.data.local.GlobalAssetLibraryStore
import com.huangguo.drama.data.local.GlobalSceneAsset
import com.huangguo.drama.data.local.ResolvedCharacterVariant
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class Wave10CharacterVariantAndGlobalLibraryTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("wave10_variants_global_lib").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun `ContinuityCategory includes AGE_STAGE and preserves legacy JSON compatibility`() {
        assertEquals("年龄阶段", ContinuityCategory.AGE_STAGE.displayName)
        assertEquals("Age/Stage", ContinuityCategory.AGE_STAGE.promptLabel)
        assertEquals(ContinuityCategory.AGE_STAGE, ContinuityCategory.fromName("AGE_STAGE"))
        assertEquals(ContinuityCategory.AGE_STAGE, ContinuityCategory.fromName("age_stage"))

        val store = ContinuityStateStore(File(tempRoot, "continuity"))
        val legacyJson = """
            {
              "version": 1,
              "projectId": "p_legacy",
              "entries": [
                {
                  "id": "e1",
                  "projectId": "p_legacy",
                  "category": "COSTUME",
                  "subjectName": "林默",
                  "description": "黑色雨衣",
                  "startEpisodeIndex": 1,
                  "endEpisodeIndex": null,
                  "isActive": true,
                  "updatedAtMs": 1000
                }
              ]
            }
        """.trimIndent()
        val imported = store.importJson("p_legacy", legacyJson)
        assertEquals(1, imported.size)
        assertEquals(ContinuityCategory.COSTUME, imported.single().category)

        store.upsertEntry(
            ContinuityEntry(
                id = "e_age",
                projectId = "p_legacy",
                category = ContinuityCategory.AGE_STAGE,
                subjectName = "林默",
                description = "十年后两鬓微白，眼角细纹",
                startEpisodeIndex = 10
            )
        )
        val reloaded = ContinuityStateStore(File(tempRoot, "continuity")).listEntries("p_legacy")
        assertTrue(reloaded.any { it.id == "e_age" && it.category == ContinuityCategory.AGE_STAGE })
    }

    @Test
    fun `CharacterVariantStore enforces shot-level priority over episode-range and stacks multi-type variants`() {
        val store = CharacterVariantStore(tempRoot)
        val projectId = "proj_w10"
        val charId = "char_lin"

        val epCostumeImg = File(tempRoot, "ep_costume.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val shotCostumeImg = File(tempRoot, "shot_costume.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        store.upsertVariant(
            CharacterVisualVariant(
                id = "v_ep_costume",
                projectId = projectId,
                characterId = charId,
                variantType = CharacterVariantType.COSTUME,
                label = "雨夜黑风衣",
                wardrobeOverride = "浸湿的黑色长风衣",
                startEpisodeIndex = 3,
                endEpisodeIndex = 8,
                localImagePath = epCostumeImg.absolutePath,
                remoteImageUrl = "https://cdn.example.com/ep_costume.png",
                updatedAtMs = 100L
            )
        )
        store.upsertVariant(
            CharacterVisualVariant(
                id = "v_shot_costume",
                projectId = projectId,
                characterId = charId,
                variantType = CharacterVariantType.COSTUME,
                label = "宴会礼服",
                wardrobeOverride = "暗纹丝绒晚礼服",
                startEpisodeIndex = 5,
                endEpisodeIndex = 5,
                boundShotIds = setOf("shot_special"),
                localImagePath = shotCostumeImg.absolutePath,
                remoteImageUrl = "https://cdn.example.com/shot_costume.png",
                updatedAtMs = 200L
            )
        )
        store.upsertVariant(
            CharacterVisualVariant(
                id = "v_injury",
                projectId = projectId,
                characterId = charId,
                variantType = CharacterVariantType.INJURY_MAKEUP,
                label = "左颊绷带",
                appearanceDelta = "左颊贴着渗血纱布",
                startEpisodeIndex = 4,
                endEpisodeIndex = 7,
                updatedAtMs = 150L
            )
        )
        store.upsertVariant(
            CharacterVisualVariant(
                id = "v_age",
                projectId = projectId,
                characterId = charId,
                variantType = CharacterVariantType.AGE_STAGE,
                label = "中年沧桑期",
                appearanceDelta = "两鬓微白，胡茬凌乱",
                startEpisodeIndex = 5,
                endEpisodeIndex = null,
                updatedAtMs = 180L
            )
        )
        store.upsertVariant(
            CharacterVisualVariant(
                id = "v_inactive",
                projectId = projectId,
                characterId = charId,
                variantType = CharacterVariantType.CUSTOM,
                label = "停用变体",
                appearanceDelta = "SHOULD_NOT_APPEAR",
                startEpisodeIndex = 1,
                isActive = false,
                updatedAtMs = 999L
            )
        )

        // Verify persistence across new store instance
        val reloadedStore = CharacterVariantStore(tempRoot)
        assertEquals(5, reloadedStore.listVariants(projectId, charId).size)
        assertTrue(reloadedStore.storeFileFor(projectId).isFile)

        // 1. Shot-bound COSTUME overrides episode-range COSTUME while stacking INJURY_MAKEUP + AGE_STAGE
        val resolvedSpecial = reloadedStore.resolveForShot(
            projectId = projectId,
            characterId = charId,
            episodeNumber = 5,
            shotId = "shot_special"
        )
        assertNotNull(resolvedSpecial)
        resolvedSpecial!!
        assertEquals("暗纹丝绒晚礼服", resolvedSpecial.wardrobeOverride)
        assertEquals(shotCostumeImg.absolutePath, resolvedSpecial.preferredImagePath)
        assertEquals("https://cdn.example.com/shot_costume.png", resolvedSpecial.preferredImageUrl)
        assertTrue(resolvedSpecial.appearanceDelta.contains("左颊贴着渗血纱布"))
        assertTrue(resolvedSpecial.appearanceDelta.contains("两鬓微白，胡茬凌乱"))
        assertFalse(resolvedSpecial.appearanceDelta.contains("SHOULD_NOT_APPEAR"))
        assertEquals(3, resolvedSpecial.activeVariants.size)
        assertTrue(resolvedSpecial.activeVariants.any { it.id == "v_shot_costume" })
        assertFalse(resolvedSpecial.activeVariants.any { it.id == "v_ep_costume" })

        // 2. Another shot in the same episode falls back to episode-range COSTUME (shot-bound does not leak)
        val resolvedNormal = reloadedStore.resolveForShot(
            projectId = projectId,
            characterId = charId,
            episodeNumber = 5,
            shotId = "shot_normal"
        )
        assertNotNull(resolvedNormal)
        resolvedNormal!!
        assertEquals("浸湿的黑色长风衣", resolvedNormal.wardrobeOverride)
        assertEquals(epCostumeImg.absolutePath, resolvedNormal.preferredImagePath)
        assertTrue(resolvedNormal.appearanceDelta.contains("左颊贴着渗血纱布"))
        assertTrue(resolvedNormal.appearanceDelta.contains("两鬓微白，胡茬凌乱"))

        // 3. Episode out of range returns null
        assertNull(reloadedStore.resolveForShot(projectId, charId, episodeNumber = 1, shotId = "shot_1"))

        // 4. Delete single variant & delete project variants
        reloadedStore.deleteVariant(projectId, "v_age")
        assertEquals(4, reloadedStore.listVariants(projectId, charId).size)
        assertTrue(reloadedStore.deleteProjectVariants(projectId))
        assertTrue(reloadedStore.listVariants(projectId).isEmpty())
    }

    @Test
    fun `deleting project variants removes pending journals and temporary files without touching other projects`() {
        val store = CharacterVariantStore(tempRoot)
        val file = store.storeFileFor("deleted")
        file.parentFile!!.mkdirs()
        val leftovers = listOf(file, File(file.parentFile, "${file.name}.pending"),
            File(file.parentFile, "${file.name}.tmp"), File(file.parentFile, "${file.name}.a1b2c3d4.tmp"),
            File(file.parentFile, "${file.name}.pending.a1b2c3d4.tmp"))
        leftovers.forEach { it.writeText("interrupted write") }
        val retained = store.storeFileFor("retained").apply { writeText("retained") }

        assertTrue(store.deleteProjectVariants("deleted"))
        leftovers.forEach { assertFalse(it.exists()) }
        assertEquals("retained", retained.readText())
        assertFalse(store.deleteProjectVariants("deleted"))

        File(file.parentFile, "${file.name}.pending").writeText("pending without main file")
        assertTrue(store.deleteProjectVariants("deleted"))
        assertFalse(File(file.parentFile, "${file.name}.pending").exists())
    }

    @Test
    fun `deleted shot bindings do not turn a shot variant into an episode variant`() {
        val store = CharacterVariantStore(tempRoot)
        val base = CharacterVisualVariant(
            id = "single", projectId = "project", characterId = "character",
            label = "单镜变体", boundShotIds = setOf("deleted"), updatedAtMs = 1L
        )
        val partial = base.copy(id = "partial", boundShotIds = setOf("deleted", "retained"))
        val episode = base.copy(id = "episode", boundShotIds = emptySet())
        val inactive = partial.copy(id = "inactive", isActive = false)
        val other = base.copy(projectId = "other")
        listOf(base, partial, episode, inactive, other).forEach(store::upsertVariant)

        store.removeShotBindings("project", setOf("deleted"))
        val reloaded = CharacterVariantStore(tempRoot)
        val variants = reloaded.variantsForMutation("project").associateBy { it.id }
        assertFalse(variants.getValue("single").isActive)
        assertTrue(variants.getValue("single").boundShotIds.isEmpty())
        assertTrue(variants.getValue("partial").isActive)
        assertEquals(setOf("retained"), variants.getValue("partial").boundShotIds)
        assertFalse(variants.getValue("inactive").isActive)
        assertEquals(episode, variants.getValue("episode"))
        assertEquals(other, reloaded.variantsForMutation("other").single())
        assertFalse(reloaded.resolveForShot("project", "character", 1, "unrelated")!!
            .activeVariants.any { it.id == "single" || it.id == "partial" })

        reloaded.removeShotBindings("project", setOf("deleted"))
        assertEquals(variants, reloaded.variantsForMutation("project").associateBy { it.id })
    }

    @Test
    fun `comic actors omit default voice fields from the library index`() {
        val store = GlobalAssetLibraryStore(tempRoot)
        val saved = store.saveActor(GlobalActorAsset(id = "comic", displayName = "林默"))
        val index = store.getIndexFile().readText()
        for (key in listOf("voiceId", "voiceStyle", "voiceSpeed", "voiceRefLocalPath")) {
            assertFalse(index.contains("\"$key\""))
        }
        assertEquals(saved, GlobalAssetLibraryStore(tempRoot).getActor(saved.id))
    }

    @Test
    fun `GlobalAssetLibraryStore deep-copies media for project deletion isolation and supports search`() {
        val store = GlobalAssetLibraryStore(tempRoot)

        // Simulate media files inside a source project directory that will later be deleted
        val sourceProjectDir = File(tempRoot, "source_project_dir").apply { mkdirs() }
        val srcPortrait = File(sourceProjectDir, "lin_portrait.png").apply {
            writeBytes("PORTRAIT_BYTES_V1".toByteArray())
        }
        val srcTurnaround = File(sourceProjectDir, "lin_turnaround.png").apply {
            writeBytes("TURNAROUND_BYTES_V1".toByteArray())
        }
        val srcVoiceRef = File(sourceProjectDir, "lin_voice.wav").apply {
            writeBytes("WAV_VOICE_REF_V1".toByteArray())
        }
        val srcVariantImg = File(sourceProjectDir, "lin_battle.png").apply {
            writeBytes("VARIANT_BATTLE_BYTES".toByteArray())
        }
        val srcSceneImg = File(sourceProjectDir, "alley_scene.jpg").apply {
            writeBytes("SCENE_ALLEY_BYTES".toByteArray())
        }

        val savedActor = store.saveActor(
            GlobalActorAsset(
                id = "actor_lin",
                displayName = "林默",
                roleTag = "男主",
                tags = listOf("悬疑", "现代", "冷峻"),
                appearancePrompt = "剑眉星目，轮廓冷峻的青年侦探",
                wardrobePrompt = "深灰羊绒长风衣",
                portraitLocalPath = srcPortrait.absolutePath,
                turnaroundLocalPath = srcTurnaround.absolutePath,
                voiceStyle = "低沉沙哑",
                voiceSpeed = 0.95f,
                voiceRefLocalPath = srcVoiceRef.absolutePath,
                defaultVariants = listOf(
                    CharacterVisualVariant(
                        id = "v_battle",
                        projectId = "proj_src",
                        characterId = "c_lin",
                        variantType = CharacterVariantType.INJURY_MAKEUP,
                        label = "雨夜战损",
                        appearanceDelta = "额角擦伤渗血",
                        wardrobeOverride = "破损的雨衣",
                        localImagePath = srcVariantImg.absolutePath
                    )
                ),
                sourceProjectId = "proj_src"
            )
        )
        val savedScene = store.saveScene(
            GlobalSceneAsset(
                id = "scene_alley",
                displayName = "霓虹雨夜旧巷",
                tags = listOf("悬疑", "雨夜"),
                environmentPrompt = "湿漉漉的青石板窄巷与闪烁红蓝霓虹",
                lightingStyle = "冷暖强对比电影霓虹逆光",
                localImagePath = srcSceneImg.absolutePath,
                sourceProjectId = "proj_src"
            )
        )

        // Verify copied paths point inside global_asset_library/actors/<id>/ and scenes/<id>/
        assertNotEquals(srcPortrait.absolutePath, savedActor.portraitLocalPath)
        assertTrue(savedActor.portraitLocalPath.contains("actors/actor_lin"))
        assertTrue(savedActor.turnaroundLocalPath.contains("actors/actor_lin"))
        assertTrue(savedActor.voiceRefLocalPath.contains("actors/actor_lin"))
        assertTrue(savedActor.defaultVariants.single().localImagePath.contains("actors/actor_lin"))
        assertNotEquals(srcSceneImg.absolutePath, savedScene.localImagePath)
        assertTrue(savedScene.localImagePath.contains("scenes/scene_alley"))

        // Delete entire source project directory — global library media MUST survive intact!
        assertTrue(sourceProjectDir.deleteRecursively())
        assertFalse(srcPortrait.exists())
        assertFalse(srcSceneImg.exists())

        val reloadedStore = GlobalAssetLibraryStore(tempRoot)
        val loadedActor = reloadedStore.getActor("actor_lin")
        assertNotNull(loadedActor)
        assertEquals("PORTRAIT_BYTES_V1", File(loadedActor!!.portraitLocalPath).readText())
        assertEquals("TURNAROUND_BYTES_V1", File(loadedActor.turnaroundLocalPath).readText())
        assertEquals("WAV_VOICE_REF_V1", File(loadedActor.voiceRefLocalPath).readText())
        assertEquals(
            "VARIANT_BATTLE_BYTES",
            File(loadedActor.defaultVariants.single().localImagePath).readText()
        )

        val loadedScene = reloadedStore.getScene("scene_alley")
        assertNotNull(loadedScene)
        assertEquals("SCENE_ALLEY_BYTES", File(loadedScene!!.localImagePath).readText())

        // Search & tag filter
        assertEquals("低沉沙哑", loadedActor.voiceStyle)
        assertEquals(0.95f, loadedActor.voiceSpeed, 0.001f)
        assertTrue(reloadedStore.listActors(query = "低沉沙哑").isEmpty())
        assertEquals("actor_lin", reloadedStore.listActors(query = "雨夜战损").single().id)
        assertEquals("actor_lin", reloadedStore.listActors(query = "雨衣").single().id)
        assertEquals("actor_lin", reloadedStore.listActors(query = "额角擦伤", tag = "悬疑").single().id)
        assertEquals(1, reloadedStore.listActors(query = "侦探", tag = "悬疑").size)
        assertEquals(0, reloadedStore.listActors(query = "侦探", tag = "古装").size)
        assertEquals(1, reloadedStore.listScenes(query = "霓虹", tag = "雨夜").size)
        assertEquals(0, reloadedStore.listScenes(query = "皇宫").size)

        // Deletion cleans up both index and isolated media dir
        assertTrue(reloadedStore.deleteActor("actor_lin"))
        assertTrue(reloadedStore.listActors().isEmpty())
        assertFalse(reloadedStore.actorMediaDir("actor_lin").exists())

        assertTrue(reloadedStore.deleteScene("scene_alley"))
        assertTrue(reloadedStore.listScenes().isEmpty())
        assertFalse(reloadedStore.sceneMediaDir("scene_alley").exists())
    }

}
