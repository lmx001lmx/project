package com.huangguo.drama.domain

import com.huangguo.drama.data.local.ProjectArcConfig
import com.huangguo.drama.data.local.ProjectArcStore
import com.huangguo.drama.data.local.StoryArcGroup
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.model.CameraMovement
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
    fun nineColumnMarkdownRoundtripPreservesMediaFieldsAndSkipsLockedShots() {
        val project = sampleProject()
        val episode = sampleEpisode()
        val characters = sampleCharacters()
        val scenes = sampleScenes()

        val shot1 = StoryboardShot(
            id = "shot_a1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.WS,
            cameraMovement = CameraMovement.PULL_OUT,
            characterIds = listOf("char_linshen"),
            sceneId = "scene_rooftop",
            emotionMood = "压迫感",
            visualPrompt = "暴雨倾盆，天台霓虹闪烁",
            narration = "夜色沉沉。",
            dialogue = "旧台词一",
            durationSeconds = 5,
            firstFrameUrl = "https://cdn.example.com/f1.png",
            lastFrameUrl = "https://cdn.example.com/l1.png",
            providerId = "kling",
            modelName = "kling-v2-master",
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            remoteTaskId = "task_1001",
            remoteVideoUrl = "https://cdn.example.com/v1.mp4",
            localVideoPath = "/local/shots/shot_a1.mp4",
            keyframeLocalPath = "/local/keyframes/shot_a1.png",
            localAudioPath = "/local/audio/shot_a1.wav",
            audioDurationMs = 4800L,
            lipSyncedVideoPath = "/local/shots/shot_a1_lip.mp4",
            sfxCue = "rain_thunder",
            transitionType = "dissolve",
            trimStartMs = 200L,
            trimEndMs = 4600L,
            audioOffsetMs = 150L
        )
        val shot2Locked = StoryboardShot(
            id = "shot_a2",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf("char_guchen"),
            sceneId = "scene_rooftop",
            emotionMood = "杀意",
            visualPrompt = "顾沉特写冷笑",
            narration = "",
            dialogue = "锁定台词不可改",
            durationSeconds = 4,
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            localVideoPath = "/local/shots/shot_a2.mp4"
        )

        val encoded = StoryboardMarkdownCodec.encodeEpisode(
            project = project,
            episode = episode,
            shots = listOf(shot1, shot2Locked),
            characters = characters,
            scenes = scenes
        )

        assertTrue(encoded.contains("<!-- ep:${episode.id} -->"))
        assertTrue(encoded.contains("<!-- shot:${shot1.id} -->"))
        assertTrue(encoded.contains("<!-- shot:${shot2Locked.id} -->"))
        assertTrue(encoded.contains("| 镜号 | 景别/运镜 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 | 时长 |"))

        // Simulate user editing shot1 (editorial fields + pipe char), attempting to edit locked shot2, and adding shot3 with unresolved character
        val editedMarkdown = encoded
            .replace(
                "全景/拉远全景 | 林深 | 暴雨天台 | 压迫感 | 暴雨倾盆，天台霓虹闪烁 | 夜色沉沉。 | 旧台词一 | 5s",
                "特写/推进特写 | 林深、苏晚 | 审讯大厅 | 爆发 | 镜头急推\\|雨滴飞溅<br>灯光骤亮 | 新旁白 | 「账本早就送到警局了。」 | 7s"
            )
            .replace("锁定台词不可改", "试图篡改锁定台词")
            .trimEnd() + "\n| #3 | 中景/固定机位 | 林深、神秘路人 | 未知地窖 | 悬疑 | 新补增镜头画面 | - | 「新台词」 | 6s |\n"

        val blocks = StoryboardMarkdownCodec.decode(editedMarkdown)
        assertEquals(1, blocks.size)
        assertEquals(episode.id, blocks.first().episodeId)
        assertEquals(3, blocks.first().rows.size)

        val preview = StoryboardMarkdownCodec.mergeIntoExistingShots(
            projectId = project.id,
            episodeId = episode.id,
            existingShots = listOf(shot1, shot2Locked),
            markdown = editedMarkdown,
            characters = characters,
            scenes = scenes,
            lockedShotIds = setOf(shot2Locked.id),
            defaultProviderId = project.defaultProviderId
        )

        assertEquals(1, preview.updatedCount)
        assertEquals(1, preview.addedCount)
        assertEquals(1, preview.skippedLockedCount)
        assertEquals(3, preview.updatedShots.size)
        assertTrue("神秘路人" in preview.unresolvedAssetNames)
        assertTrue("未知地窖" in preview.unresolvedAssetNames)

        // Verify shot1 editorial updates & strict media preservation
        val merged1 = preview.updatedShots[0]
        assertEquals(shot1.id, merged1.id)
        assertEquals(ShotScale.CU, merged1.scale)
        assertEquals(CameraMovement.PUSH_IN, merged1.cameraMovement)
        assertEquals(listOf("char_linshen", "char_suwan"), merged1.characterIds)
        assertEquals("scene_hall", merged1.sceneId)
        assertEquals("爆发", merged1.emotionMood)
        assertEquals("镜头急推|雨滴飞溅\n灯光骤亮", merged1.visualPrompt)
        assertEquals("新旁白", merged1.narration)
        assertEquals("「账本早就送到警局了。」", merged1.dialogue)
        assertEquals(7, merged1.durationSeconds)
        // Media/audio/lip-sync/trim/status MUST be strictly preserved
        assertEquals(ShotStatus.COMPLETED, merged1.status)
        assertEquals(100, merged1.progressPercent)
        assertEquals(shot1.firstFrameUrl, merged1.firstFrameUrl)
        assertEquals(shot1.lastFrameUrl, merged1.lastFrameUrl)
        assertEquals(shot1.providerId, merged1.providerId)
        assertEquals(shot1.modelName, merged1.modelName)
        assertEquals(shot1.remoteTaskId, merged1.remoteTaskId)
        assertEquals(shot1.remoteVideoUrl, merged1.remoteVideoUrl)
        assertEquals(shot1.localVideoPath, merged1.localVideoPath)
        assertEquals(shot1.keyframeLocalPath, merged1.keyframeLocalPath)
        assertEquals(shot1.localAudioPath, merged1.localAudioPath)
        assertEquals(shot1.audioDurationMs, merged1.audioDurationMs)
        assertEquals(shot1.lipSyncedVideoPath, merged1.lipSyncedVideoPath)
        assertEquals(shot1.sfxCue, merged1.sfxCue)
        assertEquals(shot1.transitionType, merged1.transitionType)
        assertEquals(shot1.trimStartMs, merged1.trimStartMs)
        assertEquals(shot1.trimEndMs, merged1.trimEndMs)
        assertEquals(shot1.audioOffsetMs, merged1.audioOffsetMs)

        // Verify locked shot2 is completely untouched
        val merged2 = preview.updatedShots[1]
        assertEquals(shot2Locked, merged2)

        // Verify newly added shot3
        val merged3 = preview.updatedShots[2]
        assertEquals(3, merged3.shotIndex)
        assertEquals(ShotStatus.DRAFT, merged3.status)
        assertEquals(listOf("char_linshen"), merged3.characterIds)
        assertEquals("「新台词」", merged3.dialogue)
        assertEquals(6, merged3.durationSeconds)
    }

    @Test
    fun specialCharactersAndOmittedLocksSurviveMarkdownImport() {
        val project = sampleProject()
        val ep = sampleEpisode()
        val actor = sampleCharacters().first().copy(name = "林、深/A&B；C")
        val shot = StoryboardShot(
            id = "shot_escape", episodeId = ep.id, projectId = project.id, shotIndex = 2,
            scale = ShotScale.MS, cameraMovement = CameraMovement.FIXED,
            characterIds = listOf(actor.id), visualPrompt = "", dialogue = "a\\|b|c\\", durationSeconds = 5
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
    fun legacySixColumnMarkdownAlignsByShotIndexAndPreservesCharactersScenesAndMedia() {
        val existing = listOf(
            StoryboardShot(
                id = "shot_legacy_1",
                episodeId = "ep_1",
                projectId = "proj_w10",
                shotIndex = 1,
                scale = ShotScale.MS,
                cameraMovement = CameraMovement.FIXED,
                characterIds = listOf("char_linshen"),
                sceneId = "scene_rooftop",
                emotionMood = "悬疑",
                visualPrompt = "旧画面",
                narration = "旧旁白",
                dialogue = "旧对白",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED,
                localVideoPath = "/local/legacy_1.mp4",
                localAudioPath = "/local/legacy_1.wav",
                trimStartMs = 100L,
                trimEndMs = 4500L
            )
        )

        val legacyMd = """
            ## 第1章：旧版格式
            | 镜号 | 景别 | 画面描述 | 旁白 | 对白 | 时长 |
            | --- | --- | --- | --- | --- | --- |
            | #1 | 大特写/仰拍压迫 | 更新后的旧版画面描述 | 更新后的旁白 | 「更新后的对白」 | 8s |
        """.trimIndent()

        val preview = StoryboardMarkdownCodec.mergeIntoExistingShots(
            projectId = "proj_w10",
            episodeId = "ep_1",
            existingShots = existing,
            markdown = legacyMd,
            characters = sampleCharacters(),
            scenes = sampleScenes()
        )

        assertEquals(1, preview.updatedCount)
        assertEquals(0, preview.addedCount)
        assertEquals(0, preview.skippedLockedCount)
        val merged = preview.updatedShots.single()
        assertEquals("shot_legacy_1", merged.id)
        assertEquals(ShotScale.ECU, merged.scale)
        assertEquals(CameraMovement.PAN_UP, merged.cameraMovement)
        assertEquals("更新后的旧版画面描述", merged.visualPrompt)
        assertEquals("更新后的旁白", merged.narration)
        assertEquals("「更新后的对白」", merged.dialogue)
        assertEquals(8, merged.durationSeconds)
        // Legacy 6-column format must not wipe characterIds / sceneId / emotionMood / media
        assertEquals(listOf("char_linshen"), merged.characterIds)
        assertEquals("scene_rooftop", merged.sceneId)
        assertEquals("悬疑", merged.emotionMood)
        assertEquals(ShotStatus.COMPLETED, merged.status)
        assertEquals("/local/legacy_1.mp4", merged.localVideoPath)
        assertEquals("/local/legacy_1.wav", merged.localAudioPath)
        assertEquals(100L, merged.trimStartMs)
        assertEquals(4500L, merged.trimEndMs)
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
            cameraMovement = CameraMovement.FIXED,
            visualPrompt = "书房门口",
            dialogue = "「第一句早就在开篇说过。」"
        )
        val shot2 = StoryboardShot(
            id = "shot_c2",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            scale = ShotScale.WS,
            cameraMovement = CameraMovement.PULL_OUT,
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
