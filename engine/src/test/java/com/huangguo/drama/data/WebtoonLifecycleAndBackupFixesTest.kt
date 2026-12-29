package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.mapArchiveMedia
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.domain.model.ComfyUiHiresFixConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WebtoonLifecycleAndBackupFixesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun comicChapter_mediaPaths_andMapArchiveMedia_includeSecondaryImagePath() {
        val chapter = ComicChapter(
            id = "ch1",
            projectId = "p1",
            chapterNumber = 1,
            title = "测试",
            panels = listOf(
                ComicPanel(
                    id = "pan1",
                    panelIndex = 0,
                    visualPrompt = "主图",
                    imagePath = "/src/main.png",
                    renderedPath = "/src/rendered.png",
                    secondaryImagePath = "/src/inset.png"
                )
            )
        )
        assertTrue(chapter.mediaPaths().contains("/src/inset.png"))

        val mapped = chapter.mapArchiveMedia { path, bucket -> "packed/$bucket/${File(path).name}" }
        assertEquals("packed/media/inset.png", mapped.panels.single().secondaryImagePath)
    }

    @Test
    fun poseTemplateStore_isolatesByProject_cleansOverflowImages_andBacksUpCorruptJson() {
        val baseDir = tempFolder.newFolder("sidecars")
        val manifestA = poseTemplateManifestFile(baseDir, "proj_a")
        val imagesA = poseTemplateImagesDir(baseDir, "proj_a").apply { mkdirs() }
        val manifestB = poseTemplateManifestFile(baseDir, "proj_b")
        assertTrue(manifestA.absolutePath != manifestB.absolutePath)

        // Write 50 templates (> 48 cap) and confirm overflow image files are deleted
        val entries = (1..50).map { idx ->
            val img = File(imagesA, "pose_$idx.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            WebtoonPoseTemplate(
                id = "pose_$idx",
                name = "模板$idx",
                imagePath = img.absolutePath,
                projectId = "proj_a"
            )
        }
        writePoseTemplateList(manifestA, entries)
        val kept = readPoseTemplateList(manifestA)
        assertEquals(48, kept.size)
        assertFalse(File(imagesA, "pose_49.png").exists())
        assertFalse(File(imagesA, "pose_50.png").exists())
        assertTrue(File(imagesA, "pose_1.png").exists())

        // Sidecar purge deletes project A's directory without touching project B
        val imagesB = poseTemplateImagesDir(baseDir, "proj_b").apply { mkdirs() }
        val imgB = File(imagesB, "pose_b.png").apply { writeBytes(byteArrayOf(4, 5)) }
        writePoseTemplateList(manifestB, listOf(WebtoonPoseTemplate("pb", "B", imagePath = imgB.absolutePath, projectId = "proj_b")))

        val report = ProjectSidecarRegistry.purgeProjectSidecars(baseDir, "proj_a")
        assertFalse(report.hasErrors)
        assertFalse(manifestA.exists())
        assertTrue(manifestB.exists())
        assertTrue(imgB.exists())

        // Corrupt JSON creates backup file and throws instead of silently returning emptyList
        manifestB.writeText("{corrupt json", Charsets.UTF_8)
        val err = runCatching { readPoseTemplateList(manifestB) }.exceptionOrNull()
        assertNotNull(err)
        assertTrue(err is IllegalStateException)
        val backups = manifestB.parentFile!!.listFiles()?.filter { it.name.contains(".corrupt.") && it.name.endsWith(".bak") }.orEmpty()
        assertTrue(backups.isNotEmpty())
    }

    @Test
    fun relationshipStore_archivesOverflowProposals_backsUpCorruptJson_andRegistersInSidecar() {
        val baseDir = tempFolder.newFolder("rel_sidecars")
        assertNotNull(ProjectSidecarRegistry.findDescriptor(ProjectSidecarRegistry.ID_WEBTOON_RELATIONSHIPS))
        assertNotNull(ProjectSidecarRegistry.findDescriptor(ProjectSidecarRegistry.ID_WEBTOON_POSE_TEMPLATES))

        val file = relationshipStateFile(baseDir, "proj_rel")
        val manyProposals = (1..70).map { i ->
            RelationshipUpdateProposal(
                id = "rp_$i",
                projectId = "proj_rel",
                sourceEpisodeNumber = i,
                characterAName = "沈砚",
                characterBName = "林晚",
                reason = "提案$i"
            )
        }
        writeProjectWebtoonScriptState(file, ProjectWebtoonScriptState(projectId = "proj_rel", pendingProposals = manyProposals))
        val loaded = readProjectWebtoonScriptState(file, "proj_rel")
        assertEquals(64, loaded.pendingProposals.size)
        assertEquals(6, loaded.archivedProposals.size)

        val report = ProjectSidecarRegistry.purgeProjectSidecars(baseDir, "proj_rel")
        assertFalse(report.hasErrors)
        assertFalse(file.exists())

        // Corrupt JSON creates backup and throws
        file.parentFile!!.mkdirs()
        file.writeText("{broken", Charsets.UTF_8)
        val err = runCatching { readProjectWebtoonScriptState(file, "proj_rel") }.exceptionOrNull()
        assertTrue(err is IllegalStateException)
        val backups = file.parentFile!!.listFiles()?.filter { it.name.contains(".corrupt.") && it.name.endsWith(".bak") }.orEmpty()
        assertTrue(backups.isNotEmpty())
    }

    @Test
    fun hiresFix_scalesProportionallyWithoutSingleEdgeDistortion_andDefaultsToBicubic() {
        val defaultCfg = ComfyUiHiresFixConfig()
        assertEquals("bicubic", defaultCfg.latentUpscaleMethod)
        assertTrue(defaultCfg.upscalerModel.contains("bicubic", ignoreCase = true))

        // Tall 1024x2560 at 2.0x -> raw 2048x5120 -> capped proportionally to 1640x4096 (NOT 2048x4096!)
        val (w, h) = ComfyUiWorkflowBuilder.computeProportionalHiresDimensions(1024, 2560, 2.0f)
        assertEquals(4096, h)
        assertTrue("Expected proportional width ~1640, got $w", w in 1632..1648)
        assertEquals(0, w % 8)
        assertEquals(0, h % 8)

        // Normal 640x1280 at 2.0x -> exact 1280x2560
        val (w2, h2) = ComfyUiWorkflowBuilder.computeProportionalHiresDimensions(640, 1280, 2.0f)
        assertEquals(1280, w2)
        assertEquals(2560, h2)

        assertEquals("bicubic", ComfyUiWorkflowBuilder.resolveLatentUpscaleMethod("Latent (bicubic)", "bicubic"))
        assertEquals("bilinear", ComfyUiWorkflowBuilder.resolveLatentUpscaleMethod("Latent", "bilinear"))
        assertEquals("nearest-exact", ComfyUiWorkflowBuilder.resolveLatentUpscaleMethod("Latent (nearest-exact)", "invalid"))
    }
}
