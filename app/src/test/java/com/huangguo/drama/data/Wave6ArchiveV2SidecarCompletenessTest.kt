package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class Wave6ArchiveV2SidecarCompletenessTest {

    private lateinit var tempRoot: File

    private val testJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("wave6_archive_v2_test_").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }


    @Test
    fun `import remains 100 percent backward compatible with legacy v2 archive lacking new sidecar fields`() {
        val legacyProject = DramaProject(
            id = "proj_legacy_v2",
            title = "旧版归档工程",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "不含 Wave6 新侧车字段的旧版 V2 ZIP"
        )
        val legacyEp = Episode(
            id = "ep_legacy_01",
            projectId = legacyProject.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "旧版剧情"
        )
        val legacyShot = StoryboardShot(
            id = "shot_legacy_01",
            episodeId = legacyEp.id,
            projectId = legacyProject.id,
            shotIndex = 1,
            visualPrompt = "海边落日",
            dialogue = "好久不见。"
        )
        val legacyPayload = ProjectBackupPayload(
            schemaVersion = ProjectBackupManager.SCHEMA_VERSION,
            archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
            project = legacyProject,
            episodes = listOf(legacyEp),
            shots = listOf(legacyShot),
            takes = emptyList()
        )
        // 手工构造不含 continuityLedgerEntryPath / styleControlsEntryPath /
        // characterVoiceSpeedsEntryPath / episodeSnapshotsEntryPath 的旧版 manifest JSON
        val legacyBytes = testJson.encodeToString(legacyPayload).encodeToByteArray()
        val legacyManifestJson = """
            {
              "archiveVersion": 2,
              "exportedAt": 1700000000000,
              "originalProjectId": "${legacyProject.id}",
              "entrySha256": {"project_backup.json":"${legacyBytes.archiveTestSha256()}"},
              "lockedShotIds": ["${legacyShot.id}"]
            }
        """.trimIndent()

        val legacyZip = File(tempRoot, "legacy_v2.zip")
        ZipOutputStream(FileOutputStream(legacyZip)).use { zos ->
            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write(legacyBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("sidecar/manifest.json"))
            zos.write(legacyManifestJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val imported = ProjectBackupManager.importPortableProjectArchive(
            zipFile = legacyZip,
            assetsTargetDir = File(tempRoot, "legacy_v2_target")
        )

        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, imported.archiveVersion)
        assertEquals(legacyProject.title, imported.project.title)
        assertTrue(imported.takes.isEmpty())
        assertEquals(1, imported.sidecar.lockedShotIds.size)
        assertEquals(imported.shots.single().id, imported.sidecar.lockedShotIds.single())
        assertNull(imported.sidecar.continuityLedgerJson)
        assertNull(imported.sidecar.styleControlsJson)
        assertNull(imported.sidecar.characterVoiceSpeedsJson)
        assertNull(imported.sidecar.episodeSnapshotsJson)
    }

    @Test
    fun `bounded zip text reader rejects entries exceeding safety limit to prevent oom`() {
        assertEquals(64L * 1024L * 1024L, ProjectBackupManager.MAX_ZIP_TEXT_ENTRY_BYTES)

        val withinLimit = ByteArray(1024) { 'a'.code.toByte() }
        val okText = ProjectBackupManager.readStreamUtf8Bounded(
            input = ByteArrayInputStream(withinLimit),
            maxBytes = 1024L,
            entryName = "sidecar/style_controls.json"
        )
        assertEquals(1024, okText.length)

        val overLimit = ByteArray(1025) { 'b'.code.toByte() }
        try {
            ProjectBackupManager.readStreamUtf8Bounded(
                input = ByteArrayInputStream(overLimit),
                maxBytes = 1024L,
                entryName = "sidecar/continuity_ledger.json"
            )
            fail("超过大小上限的条目必须抛出 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("1024"))
        }
    }

    @Test
    fun `sidecar export and restore isEmpty reflects each new optional field`() {
        assertTrue(SidecarExportBundle().isEmpty())
        assertFalse(SidecarExportBundle(continuityLedgerJson = "{}").isEmpty())
        assertFalse(SidecarExportBundle(styleControlsJson = "{}").isEmpty())
        assertFalse(SidecarExportBundle(characterVoiceSpeedsJson = "{}").isEmpty())
        assertFalse(SidecarExportBundle(episodeSnapshotsJson = "[]").isEmpty())

        assertTrue(SidecarRestorePayload().isEmpty())
        assertFalse(SidecarRestorePayload(continuityLedgerJson = "{}").isEmpty())
        assertFalse(SidecarRestorePayload(styleControlsJson = "{}").isEmpty())
        assertFalse(SidecarRestorePayload(characterVoiceSpeedsJson = "{}").isEmpty())
        assertFalse(SidecarRestorePayload(episodeSnapshotsJson = "[]").isEmpty())
    }
}
