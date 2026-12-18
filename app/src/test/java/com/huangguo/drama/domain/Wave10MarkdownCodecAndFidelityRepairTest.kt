package com.huangguo.drama.domain

import com.huangguo.drama.data.local.ProjectArcConfig
import com.huangguo.drama.data.local.ProjectArcStore
import com.huangguo.drama.data.local.StoryArcGroup
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Wave10MarkdownCodecAndFidelityRepairTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleProject(): DramaProject = DramaProject(
        id = "proj_w10",
        title = "暗夜证词",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "暴雨天台之上，旧案真相一触即发。",
        defaultProviderId = "seedance"
    )

    private fun sampleEpisode(): Episode = Episode(
        id = "ep_w10_1",
        projectId = "proj_w10",
        episodeNumber = 1,
        title = "暴雨对峙",
        synopsis = "林深与苏晚在天台面对顾沉。",
        hookEnding = "远处警笛骤响，顾沉露出诡异微笑。",
        sourceNovelText = """
            寒风呼啸，林深护着苏晚退到天台边缘，冷冷盯着阴影里的顾沉。
            “把证据交出来，今晚谁也别想离开！”顾沉沉声说道。
            苏晚咬紧牙关：「你休想掩盖当年的真相！」
            林深淡淡一笑：“账本早就送到警局了。”
        """.trimIndent()
    )

    private fun sampleCharacters(): List<CharacterAsset> = listOf(
        CharacterAsset(
            id = "char_linshen",
            projectId = "proj_w10",
            name = "林深",
            roleTag = "男主",
            appearancePrompt = "黑发青年",
            wardrobePrompt = "黑色风衣"
        ),
        CharacterAsset(
            id = "char_suwan",
            projectId = "proj_w10",
            name = "苏晚",
            roleTag = "女主",
            appearancePrompt = "长发女子",
            wardrobePrompt = "米色大衣"
        ),
        CharacterAsset(
            id = "char_guchen",
            projectId = "proj_w10",
            name = "顾沉",
            roleTag = "反派",
            appearancePrompt = "西装男子",
            wardrobePrompt = "深灰西装"
        )
    )

    private fun sampleScenes(): List<SceneAsset> = listOf(
        SceneAsset(
            id = "scene_rooftop",
            projectId = "proj_w10",
            name = "暴雨天台",
            environmentPrompt = "高楼天台积水反光",
            lightingStyle = "冷青暴雨霓虹"
        ),
        SceneAsset(
            id = "scene_hall",
            projectId = "proj_w10",
            name = "审讯大厅",
            environmentPrompt = "冷白灯光审讯室",
            lightingStyle = "高对比顶光"
        )
    )


    @Test
    fun truncatedRowsCannotReplaceAnEntireChapterWithPartialData() {
        val markdown = """
            | 镜号 | 景别 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 |
            | --- | --- | --- | --- | --- | --- | --- | --- |
            | #1 | MS | 林深 | 暴雨天台 | 紧张 | 缺两列 |
            | #2 | MS | 苏晚 | 暴雨天台 | 紧张 | 缺一列 | 旁白 |
            | #3 | MS | 顾沉 | 暴雨天台 | 紧张 | 回头 | - | 谁？ |
        """.trimIndent()
        val block = StoryboardMarkdownCodec.decode(markdown).single()
        assertEquals(3, block.malformedLine)
        assertEquals("谁？", block.rows.single().dialogue)
        val error = runCatching {
            StoryboardMarkdownCodec.mergeIntoExistingShots(
                sampleProject().id, sampleEpisode().id, emptyList(), markdown
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException && error.message.orEmpty().contains("第3行"))
    }

    @Test
    fun malformedRowsAreReportedOnlyForTheirOwnChapter() {
        val markdown = """
            <!-- ep:broken -->
            ## 第1章：残缺
            | 镜号 | 景别 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 |
            | #1 | MS | 林深 |
            <!-- ep:complete -->
            ## 第2章：完整
            | #1 | MS | 林深 | 暴雨天台 | 紧张 | 转身 | - | 走吧 |
        """.trimIndent()
        val blocks = StoryboardMarkdownCodec.decode(markdown)
        val broken = StoryboardMarkdownCodec.resolveTargetEpisodeBlock(blocks, "broken")
        assertEquals(4, broken?.malformedLine)
        val complete = StoryboardMarkdownCodec.resolveTargetEpisodeBlock(blocks, "complete")
        assertEquals("走吧", complete?.requireCompleteRows()?.single()?.dialogue)
        assertTrue(StoryboardMarkdownCodec.resolveTargetEpisodeBlock(blocks, "other", 2) == null)
    }

    @Test
    fun oldStoryboardTablesRetainBindingsAndExportEightComicColumns() {
        val project = sampleProject()
        val ep = sampleEpisode()
        val nine = """
            | 镜号 | 景别/运镜 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 | 时长 |
            | #1 | MS／推近 | 林深 | 暴雨天台 | 紧张 | 回头 | 雨停了 | 谁？ | 3秒 |
        """.trimIndent()
        val original = StoryboardMarkdownCodec.mergeIntoExistingShots(
            project.id, ep.id, emptyList(), nine, sampleCharacters(), sampleScenes()
        ).updatedShots.single()
        assertEquals(listOf("char_linshen"), original.characterIds)
        assertEquals("scene_rooftop", original.sceneId)
        assertEquals("谁？", original.dialogue)
        val six = "| #1 | MS/固定 | 躲藏 | 一片寂静 | 嘘 | 4秒 |"
        val updated = StoryboardMarkdownCodec.mergeIntoExistingShots(
            project.id, ep.id, listOf(original), six
        ).updatedShots.single()
        assertEquals(original.characterIds, updated.characterIds)
        assertEquals(original.sceneId, updated.sceneId)
        val markdown = StoryboardMarkdownCodec.encodeEpisode(project, ep, listOf(updated), sampleCharacters(), sampleScenes())
        assertTrue(markdown.contains("| 镜号 | 景别 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 |"))
        val row = StoryboardMarkdownCodec.decode(markdown).single().requireCompleteRows().single()
        assertEquals(ShotScale.MS.label, row.scaleRaw)
        assertEquals("躲藏", row.visualPrompt)
        assertEquals("一片寂静", row.narration)
        assertEquals("嘘", row.dialogue)
    }

    @Test
    fun specialCharactersAndOmittedLocksSurviveMarkdownImport() {
        val project = sampleProject()
        val ep = sampleEpisode()
        val actor = sampleCharacters().first().copy(name = "林、深/A&B；C")
        val shot = StoryboardShot(
            id = "shot_escape", episodeId = ep.id, projectId = project.id, shotIndex = 2,
            scale = ShotScale.MS,
            characterIds = listOf(actor.id), visualPrompt = "", dialogue = "a\\|b|c\\"
        )
        val locked = shot.copy(id = "shot_locked", shotIndex = 1)
        val markdown = StoryboardMarkdownCodec.encodeEpisode(project, ep, listOf(shot), listOf(actor))
        val row = StoryboardMarkdownCodec.decode(markdown).single().rows.single()
        assertEquals(listOf(actor.name), row.characterNames)
        assertEquals(shot.dialogue, row.dialogue)
        assertEquals("", row.visualPrompt)
        val result = StoryboardMarkdownCodec.mergeIntoExistingShots(
            projectId = project.id, episodeId = ep.id, existingShots = listOf(locked, shot),
            markdown = markdown, characters = listOf(actor.copy(name = "已改名")), scenes = emptyList(),
            lockedShotIds = setOf(locked.id)
        )
        assertEquals(locked, result.updatedShots.first())
        assertEquals(shot.characterIds, result.updatedShots.last().characterIds)
        assertEquals(listOf(actor.name), result.unresolvedAssetNames.toList())
    }


    @Test
    fun projectArcStorePersistsAndSyncsSplitAndDelete() {
        val sidecarDir = tempFolder.newFolder("sidecar_arcs")
        val store = ProjectArcStore(sidecarDir)
        val projectId = "proj_arc_01"

        store.upsertArc(
            projectId,
            StoryArcGroup(
                id = "arc_1",
                title = "第一卷：初入迷局",
                summary = "主角卷入旧案",
                episodeIds = listOf("ep_1", "ep_2")
            )
        )
        store.upsertArc(
            projectId,
            StoryArcGroup(
                id = "arc_2",
                title = "第二卷：绝地反击",
                episodeIds = listOf("ep_3", "ep_4")
            )
        )

        // Verify JSON file exists under sidecarRootDir/project_arcs/
        val arcFile = File(File(sidecarDir, "project_arcs"), "project_arcs_proj_arc_01.json")
        assertTrue(arcFile.exists() && arcFile.length() > 0L)

        // Reassign ep_2 from arc_1 to arc_2
        val afterAssign = store.assignEpisodesToArc(projectId, "arc_2", listOf("ep_2"))
        assertEquals(listOf("ep_1"), afterAssign.arcs.first { it.id == "arc_1" }.episodeIds)
        assertEquals(listOf("ep_3", "ep_4", "ep_2"), afterAssign.arcs.first { it.id == "arc_2" }.episodeIds)

        // Split ep_1 into ep_1 + ep_1_b + ep_1_c (new-siblings convention)
        val afterSplit1 = store.syncAfterEpisodeSplit(projectId, "ep_1", listOf("ep_1_b", "ep_1_c"))
        assertEquals(
            listOf("ep_1", "ep_1_b", "ep_1_c"),
            afterSplit1.arcs.first { it.id == "arc_1" }.episodeIds
        )

        // Split ep_3 with full replacement list including source
        val afterSplit2 = store.syncAfterEpisodeSplit(projectId, "ep_3", listOf("ep_3", "ep_3_b"))
        assertEquals(
            listOf("ep_3", "ep_3_b", "ep_4", "ep_2"),
            afterSplit2.arcs.first { it.id == "arc_2" }.episodeIds
        )

        // Delete episodes across arcs
        val afterDelete = store.syncAfterEpisodesDeleted(projectId, listOf("ep_1_b", "ep_4"))
        assertEquals(listOf("ep_1", "ep_1_c"), afterDelete.arcs.first { it.id == "arc_1" }.episodeIds)
        assertEquals(listOf("ep_3", "ep_3_b", "ep_2"), afterDelete.arcs.first { it.id == "arc_2" }.episodeIds)

        // Reload from fresh store instance
        val reloaded = ProjectArcStore(sidecarDir).getArcConfig(projectId)
        assertEquals(afterDelete.arcs, reloaded.arcs)

        // Corrupted JSON gracefully falls back to empty config
        arcFile.writeText("{not valid json!!!")
        val recovered: ProjectArcConfig = ProjectArcStore(sidecarDir).getArcConfig(projectId)
        assertEquals(projectId, recovered.projectId)
        assertTrue(recovered.arcs.isEmpty())
        val original = arcFile.readText()
        assertTrue(runCatching { store.saveArcConfig(recovered) }.isFailure)
        assertTrue(runCatching {
            store.upsertArc(projectId, StoryArcGroup(id = "new_arc", title = "新卷"))
        }.isFailure)
        assertEquals(original, arcFile.readText())
    }

    @Test
    fun repairMissingFidelityDialoguesFallsBackDeterministicallyAndRespectsLockedShots() = runBlocking {
        val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient()))
        val project = sampleProject()
        val episode = sampleEpisode()
        val characters = sampleCharacters()
        val scenes = sampleScenes()

        val shot1LockedEmpty = StoryboardShot(
            id = "shot_locked_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "天台全景",
            dialogue = "",
            sceneId = "scene_rooftop"
        )
        val shot2UnlockedEmpty = StoryboardShot(
            id = "shot_unlocked_2",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "苏晚神情紧绷",
            dialogue = "",
            characterIds = listOf("char_suwan"),
            sceneId = "scene_rooftop"
        )
        val shot3UnlockedHasDialogue = StoryboardShot(
            id = "shot_unlocked_3",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 3,
            visualPrompt = "顾沉冷笑",
            dialogue = "「把证据交出来，今晚谁也别想离开！」",
            characterIds = listOf("char_guchen"),
            sceneId = "scene_rooftop"
        )

        val offlineConfig = LlmModelConfig(apiKey = "", baseUrl = "https://api.deepseek.com/v1")
        val missing = listOf("你休想掩盖当年的真相！", "账本早就送到警局了。")

        val patches = generator.repairMissingFidelityDialogues(
            config = offlineConfig,
            project = project,
            episode = episode,
            existingShots = listOf(shot1LockedEmpty, shot2UnlockedEmpty, shot3UnlockedHasDialogue),
            missingDialogues = missing,
            characters = characters,
            scenes = scenes,
            lockedShotIds = setOf(shot1LockedEmpty.id)
        )

        assertEquals(2, patches.size)
        // Must NEVER emit UPDATE_SHOT targeting locked shot
        assertFalse(patches.any { it.action == "UPDATE_SHOT" && it.targetShotId == shot1LockedEmpty.id })

        // First missing dialogue should UPDATE_SHOT the unlocked empty shot2
        val firstPatch = patches[0]
        assertEquals("UPDATE_SHOT", firstPatch.action)
        assertEquals(shot2UnlockedEmpty.id, firstPatch.targetShotId)
        assertTrue(firstPatch.dialogue.contains("你休想掩盖当年的真相！"))
        assertTrue("char_suwan" in firstPatch.characterIds)

        // Second missing dialogue has no empty unlocked shot left -> INSERT_AFTER last unlocked shot
        val secondPatch = patches[1]
        assertEquals("INSERT_AFTER", secondPatch.action)
        assertEquals(shot3UnlockedHasDialogue.id, secondPatch.targetShotId)
        assertTrue(secondPatch.dialogue.contains("账本早就送到警局了。"))
        assertTrue(secondPatch.visualPrompt.isNotBlank())
        assertTrue("char_linshen" in secondPatch.characterIds)

        // Empty missingDialogues returns empty list
        val emptyResult = generator.repairMissingFidelityDialogues(
            config = offlineConfig,
            project = project,
            episode = episode,
            existingShots = listOf(shot2UnlockedEmpty),
            missingDialogues = emptyList(),
            characters = characters,
            scenes = scenes
        )
        assertNotNull(emptyResult)
        assertTrue(emptyResult.isEmpty())
    }

    @Test
    fun `wave15 deterministic fidelity repair inserts missing dialogue chronologically relative to sourceNovelText`() = runTest {
        val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient()))
        val project = DramaProject(
            id = "proj_chrono",
            title = "时序测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "测试按原著顺序补齐对白"
        )
        val sourceText = """
            林深推开书房门说道：「第一句早就在开篇说过。」
            苏晚低声回应：「第二句漏掉的中间台词。」
            林深转身望向窗外：「第三句留在章节末尾。」
        """.trimIndent()
        val episode = Episode(
            id = "ep_chrono",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 时序",
            synopsis = "书房对话",
            sourceNovelText = sourceText
        )
        val shot1 = StoryboardShot(
            id = "shot_c1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.MS,
            visualPrompt = "书房门口",
            dialogue = "「第一句早就在开篇说过。」"
        )
        val shot2 = StoryboardShot(
            id = "shot_c2",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            scale = ShotScale.WS,
            visualPrompt = "书房窗边",
            dialogue = "「第三句留在章节末尾。」"
        )
        val patches = generator.buildDeterministicFidelityPatches(
            episode = episode,
            orderedShots = listOf(shot1, shot2),
            missingDialogues = listOf("第二句漏掉的中间台词。"),
            characters = emptyList(),
            scenes = emptyList(),
            lockedShotIds = emptySet()
        )
        assertEquals(1, patches.size)
        assertEquals("INSERT_AFTER", patches.first().action)
        assertEquals(shot1.id, patches.first().targetShotId)
    }
}
