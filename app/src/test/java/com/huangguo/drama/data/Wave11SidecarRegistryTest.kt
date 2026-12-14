package com.huangguo.drama.data

import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.CharacterVariantType
import com.huangguo.drama.data.local.CharacterVisualVariant
import com.huangguo.drama.data.local.GlobalAssetLibraryStore
import com.huangguo.drama.data.local.ProjectArcStore
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.ShotSfxMixStore
import com.huangguo.drama.data.local.SidecarScope
import com.huangguo.drama.data.local.SidecarStorageLayout
import com.huangguo.drama.data.local.StoryArcGroup
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Wave11SidecarRegistryTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("wave11_sidecar_registry_test_").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun `registry catalogs all 11 sidecar stores with accurate scopes and flags`() {
        val all = ProjectSidecarRegistry.descriptors
        assertEquals(11, all.size)

        val uniqueIds = all.map { it.id }.toSet()
        assertEquals(11, uniqueIds.size)

        val expectedClassNames = setOf(
            "CharacterVariantStore",
            "ContinuityStateStore",
            "EpisodeSnapshotStore",
            "GlobalAssetLibraryStore",
            "ProjectArcStore",
            "ProjectLifecycleStore",
            "ProjectModelRoutingStore",
            "PromptPresetStore",
            "SecureConfigStore",
            "ShotReviewNoteStore",
            "ShotSfxMixStore"
        )
        assertEquals(expectedClassNames, all.map { it.storeClassName }.toSet())

        val globalStores = ProjectSidecarRegistry.globalDescriptors()
        assertEquals(
            setOf(
                ProjectSidecarRegistry.ID_GLOBAL_ASSET_LIBRARY,
                ProjectSidecarRegistry.ID_PROMPT_PRESETS,
                ProjectSidecarRegistry.ID_SECURE_CONFIG
            ),
            globalStores.map { it.id }.toSet()
        )
        for (global in globalStores) {
            assertEquals(SidecarScope.GLOBAL_APP, global.scope)
            assertFalse("Global store ${global.id} must not be included in portable backup", global.includeInPortableBackup)
            assertFalse("Global store ${global.id} must not cascade-delete with project", global.cascadeDeleteWithProject)
        }

        val projectStores = ProjectSidecarRegistry.projectScopedDescriptors()
        assertEquals(8, projectStores.size)

        // Shared multi-project JSON files must never be whole-file cascade-deleted
        val sharedStores = all.filter { it.storageLayout == SidecarStorageLayout.SHARED_MULTI_PROJECT_FILE }
        assertEquals(
            setOf(
                ProjectSidecarRegistry.ID_PROJECT_LIFECYCLE,
                ProjectSidecarRegistry.ID_SHOT_REVIEW_NOTES,
                ProjectSidecarRegistry.ID_SHOT_SFX_MIX
            ),
            sharedStores.map { it.id }.toSet()
        )
        for (shared in sharedStores) {
            assertFalse("Shared file ${shared.id} must not whole-file cascade delete", shared.cascadeDeleteWithProject)
            assertTrue("Shared file ${shared.id} should be marked for portable backup", shared.includeInPortableBackup)
        }

        val cascadeStores = ProjectSidecarRegistry.cascadeDeletableDescriptors()
        assertEquals(
            setOf(
                ProjectSidecarRegistry.ID_CHARACTER_VARIANTS,
                ProjectSidecarRegistry.ID_CONTINUITY_STATE,
                ProjectSidecarRegistry.ID_EPISODE_SNAPSHOTS,
                ProjectSidecarRegistry.ID_PROJECT_ARCS,
                ProjectSidecarRegistry.ID_PROJECT_MODEL_ROUTING
            ),
            cascadeStores.map { it.id }.toSet()
        )

        assertNotNull(ProjectSidecarRegistry.findDescriptor(ProjectSidecarRegistry.ID_SECURE_CONFIG))
        assertNull(ProjectSidecarRegistry.findDescriptor("non_existent_store"))
    }

    @Test
    fun `listProjectSidecarFiles discovers all project-scoped files and isolates other projects`() {
        val projectA = "proj_alpha_01"
        val projectB = "proj_beta_02"

        populateAllProjectSidecars(tempRoot, projectA, episodeId = "ep_a1")
        populateAllProjectSidecars(tempRoot, projectB, episodeId = "ep_b1")
        populateSharedAndGlobalSidecars(tempRoot)

        val foundA = ProjectSidecarRegistry.listProjectSidecarFiles(tempRoot, projectA)
        assertEquals(5, foundA.size)
        val relativeA = foundA.map { tempRoot.toPath().relativize(it.toPath()).toString().replace(File.separatorChar, '/') }.toSet()
        assertEquals(
            setOf(
                "character_variants/variants_proj_alpha_01.json",
                "continuity_ledger/continuity_proj_alpha_01.json",
                "project_arcs/project_arcs_proj_alpha_01.json",
                "project_routing/routing_proj_alpha_01.json",
                "episode_snapshots/snapshot_ep_a1.json"
            ),
            relativeA
        )

        assertTrue(ProjectSidecarRegistry.listProjectSidecarFiles(tempRoot, "   ").isEmpty())
        assertTrue(ProjectSidecarRegistry.listProjectSidecarFiles(tempRoot, "proj_missing").isEmpty())
    }

    @Test
    fun `resolveProjectSidecarFile matches store sanitization for special-character project IDs`() {
        val weirdProjectId = "剧集:第1季/测试#99"

        val variantStore = CharacterVariantStore(tempRoot)
        val arcStore = ProjectArcStore(tempRoot)
        val routingStore = ProjectModelRoutingStore(tempRoot)

        assertEquals(
            variantStore.storeFileFor(weirdProjectId).canonicalFile,
            ProjectSidecarRegistry.resolveProjectSidecarFile(
                tempRoot,
                ProjectSidecarRegistry.ID_CHARACTER_VARIANTS,
                weirdProjectId
            )?.canonicalFile
        )
        assertEquals(
            arcStore.getArcFile(weirdProjectId).canonicalFile,
            ProjectSidecarRegistry.resolveProjectSidecarFile(
                tempRoot,
                ProjectSidecarRegistry.ID_PROJECT_ARCS,
                weirdProjectId
            )?.canonicalFile
        )
        assertEquals(
            routingStore.routingFileFor(weirdProjectId).canonicalFile,
            ProjectSidecarRegistry.resolveProjectSidecarFile(
                tempRoot,
                ProjectSidecarRegistry.ID_PROJECT_MODEL_ROUTING,
                weirdProjectId
            )?.canonicalFile
        )
        assertEquals(
            File(File(tempRoot, ContinuityStateStore.DEFAULT_SUBDIR), "continuity_${ContinuityStateStore.toSafeProjectId(weirdProjectId)}.json").canonicalFile,
            ProjectSidecarRegistry.resolveProjectSidecarFile(
                tempRoot,
                ProjectSidecarRegistry.ID_CONTINUITY_STATE,
                weirdProjectId
            )?.canonicalFile
        )
        assertNull(
            ProjectSidecarRegistry.resolveProjectSidecarFile(
                tempRoot,
                ProjectSidecarRegistry.ID_GLOBAL_ASSET_LIBRARY,
                weirdProjectId
            )
        )
    }

    @Test
    fun `purgeProjectSidecars deletes target project files and preserves other projects and global stores`() {
        val projectA = "proj_delete_me"
        val projectB = "proj_keep_me"

        populateAllProjectSidecars(tempRoot, projectA, episodeId = "ep_del_1")
        populateAllProjectSidecars(tempRoot, projectB, episodeId = "ep_keep_1")
        val preservedFiles = populateSharedAndGlobalSidecars(tempRoot)

        val expectedFilesA = ProjectSidecarRegistry.listProjectSidecarFiles(tempRoot, projectA)
        val expectedBytesA = expectedFilesA.sumOf { it.length() }
        assertEquals(5, expectedFilesA.size)

        // Add a stale sibling .tmp file to verify cleanup
        val staleTmp = File(expectedFilesA.first().parentFile, "${expectedFilesA.first().name}.tmp")
        staleTmp.writeText("stale_tmp")
        assertTrue(staleTmp.exists())

        val report = ProjectSidecarRegistry.purgeProjectSidecars(tempRoot, projectA)
        assertFalse(report.hasErrors)
        assertEquals(projectA, report.projectId)
        assertEquals(5, report.deletedCount)
        assertEquals(expectedBytesA, report.freedBytes)
        assertEquals(5, report.deletedPaths.size)
        assertFalse(staleTmp.exists())

        // Target project files are gone
        assertTrue(ProjectSidecarRegistry.listProjectSidecarFiles(tempRoot, projectA).isEmpty())

        // Other project's sidecars remain intact
        assertEquals(5, ProjectSidecarRegistry.listProjectSidecarFiles(tempRoot, projectB).size)

        // Shared multi-project files and global app stores remain intact
        for (file in preservedFiles) {
            assertTrue("Preserved file should still exist: ${file.path}", file.exists())
        }

        // Blank projectId returns graceful error report
        val blankReport = ProjectSidecarRegistry.purgeProjectSidecars(tempRoot, "   ")
        assertTrue(blankReport.hasErrors)
        assertEquals(0, blankReport.deletedCount)
    }

    @Test
    fun `portable backup collect and atomic restore roundtrip preserves bytes and supports ID remapping`() {
        val srcDir = File(tempRoot, "src").apply { mkdirs() }
        val dstSameIdDir = File(tempRoot, "dst_same").apply { mkdirs() }
        val dstRemappedDir = File(tempRoot, "dst_remapped").apply { mkdirs() }

        val srcProjectId = "proj_backup_src"
        val dstProjectId = "proj_backup_imported"

        populateAllProjectSidecars(srcDir, srcProjectId, episodeId = "ep_bak_1")
        populateSharedAndGlobalSidecars(srcDir)

        val collected = ProjectSidecarRegistry.collectPortableBackupEntries(srcDir, srcProjectId)
        assertEquals(5, collected.size)
        assertFalse(collected.keys.any { it.contains("global_asset_library") || it.contains("prompt_presets") || it.contains("datastore") })

        // Restore with same project ID
        val sameRestore = ProjectSidecarRegistry.restorePortableBackupEntries(dstSameIdDir, srcProjectId, collected)
        assertFalse(sameRestore.hasErrors)
        assertEquals(5, sameRestore.restoredCount)
        assertEquals(collected.values.sumOf { it.size.toLong() }, sameRestore.restoredBytes)
        assertTrue(sameRestore.rejectedPaths.isEmpty())

        for ((relPath, expectedBytes) in collected) {
            val restoredFile = File(dstSameIdDir, relPath)
            assertTrue("Expected restored file at $relPath", restoredFile.exists())
            assertArrayEquals(expectedBytes, restoredFile.readBytes())
        }

        // Verify no leftover .tmp files in restored directory
        val leftoverTmpFiles = dstSameIdDir.walkTopDown().filter { it.isFile && it.name.endsWith(".tmp") }.toList()
        assertTrue("No leftover .tmp files should remain", leftoverTmpFiles.isEmpty())

        // Restore with remapped project ID (e.g., importing archive as a new project)
        val remappedRestore = ProjectSidecarRegistry.restorePortableBackupEntries(
            dstRemappedDir, dstProjectId, collected, srcProjectId, mapOf("ep_bak_1" to "ep_copy")
        )
        assertFalse(remappedRestore.hasErrors)
        assertEquals(5, remappedRestore.restoredCount)
        val snapshot = File(dstRemappedDir, "episode_snapshots/snapshot_ep_copy.json")
        assertTrue(snapshot.readText().contains(dstProjectId))
        val existing = snapshot.readBytes()
        val conflict = ProjectSidecarRegistry.restorePortableBackupEntries(
            dstRemappedDir, "another", collected, srcProjectId, mapOf("ep_bak_1" to "ep_copy")
        )
        assertTrue(conflict.hasErrors)
        assertArrayEquals(existing, snapshot.readBytes())

        val remappedVariantFile = ProjectSidecarRegistry.resolveProjectSidecarFile(
            dstRemappedDir,
            ProjectSidecarRegistry.ID_CHARACTER_VARIANTS,
            dstProjectId
        )
        assertNotNull(remappedVariantFile)
        assertTrue(remappedVariantFile!!.exists())
        assertArrayEquals(
            collected["character_variants/variants_proj_backup_src.json"],
            remappedVariantFile.readBytes()
        )
    }

    @Test
    fun `restorePortableBackupEntries rejects path traversal absolute paths and unregistered directories`() {
        val dstDir = File(tempRoot, "sandbox_target").apply { mkdirs() }
        val payload = """{"safe":true}""".toByteArray(Charsets.UTF_8)
        val maliciousEntries = linkedMapOf(
            "../escaped.json" to payload,
            "character_variants/../../escaped2.json" to payload,
            "/etc/passwd" to payload,
            "C:\\Windows\\system.ini" to payload,
            "character_variants\\variants_p1.json" to payload,
            "datastore/huangguo_model_configs.preferences_pb" to payload,
            "global_asset_library/library_index.json" to payload,
            "unknown_dir/file.json" to payload,
            "character_variants/variants_p1.json.tmp" to payload,
            "character_variants/bad\u0000name.json" to payload,
            "   " to payload,
            "character_variants/variants_p1.json" to payload
        )

        val report = ProjectSidecarRegistry.restorePortableBackupEntries(dstDir, "p1", maliciousEntries)
        assertTrue(report.hasErrors)
        assertEquals(1, report.restoredCount)
        assertEquals(11, report.rejectedPaths.size)
        assertTrue(report.errors.isEmpty())

        // Verify escaped files were never created outside dstDir
        assertFalse(File(tempRoot, "escaped.json").exists())
        assertFalse(File(tempRoot, "escaped2.json").exists())
        assertFalse(File(dstDir, "datastore/huangguo_model_configs.preferences_pb").exists())
        assertFalse(File(dstDir, "global_asset_library/library_index.json").exists())

        // Valid sibling entry still succeeded
        val validFile = File(dstDir, "character_variants/variants_p1.json")
        assertTrue(validFile.exists())
        assertArrayEquals(payload, validFile.readBytes())
    }

    @Test
    fun `auditOrphanedSidecars detects orphaned project and episode sidecars accurately`() {
        val activeProject = "proj_active_01"
        val activeWeirdProject = "剧集/活跃#02"
        val orphanProject = "proj_deleted_99"

        populateAllProjectSidecars(tempRoot, activeProject, episodeId = "ep_active_1")
        populateAllProjectSidecars(tempRoot, activeWeirdProject, episodeId = "ep_active_2")
        populateAllProjectSidecars(tempRoot, orphanProject, episodeId = "ep_orphan_99")
        populateSharedAndGlobalSidecars(tempRoot)

        // Add a stray .tmp file that should be ignored by orphan audit
        val strayTmp = File(File(tempRoot, "project_arcs"), "project_arcs_stale.json.tmp")
        strayTmp.writeText("temp")

        val report = ProjectSidecarRegistry.auditOrphanedSidecars(
            baseDir = tempRoot,
            activeProjectIds = setOf(activeProject, activeWeirdProject)
        )

        assertEquals(15, report.scannedFileCount)
        assertEquals(5, report.orphanedCount)
        assertEquals(
            setOf(
                ProjectSidecarRegistry.ID_CHARACTER_VARIANTS,
                ProjectSidecarRegistry.ID_CONTINUITY_STATE,
                ProjectSidecarRegistry.ID_EPISODE_SNAPSHOTS,
                ProjectSidecarRegistry.ID_PROJECT_ARCS,
                ProjectSidecarRegistry.ID_PROJECT_MODEL_ROUTING
            ),
            report.orphanedEntries.map { it.storeId }.toSet()
        )
        assertTrue(report.orphanedEntries.all { it.inferredProjectId == orphanProject })
        assertTrue(report.totalOrphanedBytes > 0L)
        assertEquals(
            report.orphanedEntries.sumOf { it.sizeBytes },
            report.totalOrphanedBytes
        )
    }

    private fun populateAllProjectSidecars(baseDir: File, projectId: String, episodeId: String) {
        // 1. CharacterVariantStore
        val variantStore = CharacterVariantStore(baseDir)
        variantStore.upsertVariant(
            CharacterVisualVariant(
                id = "var_$projectId",
                projectId = projectId,
                characterId = "char_1",
                variantType = CharacterVariantType.COSTUME,
                label = "夜行黑衣"
            )
        )

        // 2. ContinuityStateStore (write canonical JSON payload directly for pure-JVM compatibility)
        val continuityFile = ProjectSidecarRegistry.resolveProjectSidecarFile(
            baseDir,
            ProjectSidecarRegistry.ID_CONTINUITY_STATE,
            projectId
        )!!
        continuityFile.parentFile?.mkdirs()
        continuityFile.writeText(
            """{"version":1,"projectId":"$projectId","entries":[{"id":"c1","projectId":"$projectId","category":"COSTUME","subjectName":"主角","description":"黑色风衣","startEpisodeIndex":1,"isActive":true}]}"""
        )

        // 3. ProjectArcStore
        val arcStore = ProjectArcStore(baseDir)
        arcStore.upsertArc(
            projectId,
            StoryArcGroup(
                id = "arc_1",
                title = "第一卷",
                episodeIds = listOf(episodeId)
            )
        )

        // 4. ProjectModelRoutingStore
        val routingStore = ProjectModelRoutingStore(baseDir)
        routingStore.saveRouting(
            ProjectModelRoutingConfig(
                projectId = projectId,
                videoProviderId = "kling",
                videoModelName = "kling-v2"
            )
        )

        // 5. EpisodeSnapshotStore (canonical JSON array containing projectId)
        val snapshotsDir = File(baseDir, "episode_snapshots").apply { mkdirs() }
        val snapshotFile = File(snapshotsDir, "snapshot_${EpisodeSnapshotStore.toSafeEpisodeId(episodeId)}.json")
        snapshotFile.writeText(
            """[{"id":"snap_$episodeId","projectId":"$projectId","episodeId":"$episodeId","label":"v1","shotCount":2,"totalDurationSeconds":10,"createdAt":1000,"shots":[]}]"""
        )
    }

    private fun populateSharedAndGlobalSidecars(baseDir: File): List<File> {
        val lifecycleFile = File(baseDir, ProjectLifecycleStore.DEFAULT_FILE_NAME).apply {
            writeText("""{"proj_other":{"projectId":"proj_other","isPinned":true}}""")
        }
        val reviewNotesFile = File(baseDir, "shot_review_notes.json").apply {
            writeText("""[{"id":"n1","shotId":"s1","episodeId":"e1","projectId":"proj_other","comment":"ok"}]""")
        }
        val sfxMixFile = File(baseDir, ShotSfxMixStore.DEFAULT_FILE_NAME).apply {
            writeText("""{"s1":{"sfxOffsetMs":100,"sfxGain":0.8}}""")
        }
        val presetsFile = File(baseDir, PromptPresetStore.PRESETS_FILE_NAME).apply {
            writeText("""[]""")
        }
        val globalLibIndex = File(File(baseDir, GlobalAssetLibraryStore.DEFAULT_SUBDIR), "library_index.json").apply {
            parentFile?.mkdirs()
            writeText("""{"version":1,"actors":[],"scenes":[]}""")
        }
        val secureConfigPb = File(File(baseDir, "datastore"), "huangguo_model_configs.preferences_pb").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        return listOf(lifecycleFile, reviewNotesFile, sfxMixFile, presetsFile, globalLibIndex, secureConfigPb)
    }
}
