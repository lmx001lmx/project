package com.huangguo.drama.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShotReviewNoteStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(fileName: String = "shot_review_notes.json"): Pair<ShotReviewNoteStore, File> {
        val file = File(tempFolder.root, fileName)
        return ShotReviewNoteStore(file) to file
    }

    @Test
    fun `addNote trims comment and queries by project episode shot sorted descending`() = runBlocking {
        val (store, file) = newStore()

        val n1 = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_1",
            tag = ReviewIssueTag.ARTIFACT,
            comment = "  背景出现穿帮路人  "
        )
        Thread.sleep(5L)
        val n2 = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_1",
            tag = ReviewIssueTag.DIALOGUE,
            comment = "第2秒口型滞后"
        )
        Thread.sleep(5L)
        val n3 = store.addNote(
            projectId = "proj_1",
            episodeId = "ep_2",
            shotId = "shot_2",
            tag = ReviewIssueTag.COMPOSITION,
            comment = "转场偏慢"
        )
        Thread.sleep(5L)
        val n4 = store.addNote(
            projectId = "proj_2",
            episodeId = "ep_3",
            shotId = "shot_3",
            tag = ReviewIssueTag.OUTFIT,
            comment = "主角外套颜色前后不一致"
        )

        assertEquals("背景出现穿帮路人", n1.comment)
        assertEquals(ReviewIssueTag.ARTIFACT, n1.tag)
        assertFalse(n1.resolved)
        assertEquals(0L, n1.resolvedAt)

        val proj1Notes = store.getNotesForProject("proj_1")
        assertEquals(listOf(n3.id, n2.id, n1.id), proj1Notes.map { it.id })

        val ep1Notes = store.getNotesForEpisode("ep_1")
        assertEquals(listOf(n2.id, n1.id), ep1Notes.map { it.id })

        val shot1Notes = store.getNotesForShot("shot_1")
        assertEquals(listOf(n2.id, n1.id), shot1Notes.map { it.id })

        assertEquals(listOf(n4.id), store.getNotesForProject("proj_2").map { it.id })
        assertEquals(4, store.loadAll().size)

        // 原子写入后不应残留 .tmp 文件
        assertTrue(file.exists())
        assertFalse(File(file.parentFile, "${file.name}.tmp").exists())
    }

    @Test
    fun `getUnresolvedShotIds filters by episode and excludes resolved shots`() = runBlocking {
        val (store, _) = newStore()

        val s1NoteA = store.addNote("p1", "ep_1", "shot_1", ReviewIssueTag.COMPOSITION, "画面偏右")
        val s1NoteB = store.addNote("p1", "ep_1", "shot_1", ReviewIssueTag.DIALOGUE, "字幕漏字")
        val s2Note = store.addNote("p1", "ep_1", "shot_2", ReviewIssueTag.ARTIFACT, "手指畸变")
        store.addNote("p1", "ep_2", "shot_9", ReviewIssueTag.OTHER, "其他章节问题")

        assertEquals(setOf("shot_1", "shot_2"), store.getUnresolvedShotIds("ep_1"))

        // 仅解决 shot_1 的其中一条，shot_1 仍应留在未解决集合
        store.toggleResolved(s1NoteA.id, true)
        assertEquals(setOf("shot_1", "shot_2"), store.getUnresolvedShotIds("ep_1"))

        // 解决 shot_1 的第二条后，shot_1 移出未解决集合
        store.toggleResolved(s1NoteB.id, true)
        assertEquals(setOf("shot_2"), store.getUnresolvedShotIds("ep_1"))

        // 全部解决后为空集合
        store.toggleResolved(s2Note.id, true)
        assertTrue(store.getUnresolvedShotIds("ep_1").isEmpty())
    }

    @Test
    fun `toggleResolved marks resolved and reopens and returns null for unknown id`() = runBlocking {
        val (store, _) = newStore()

        val note = store.addNote("p1", "ep_1", "shot_1", ReviewIssueTag.DIALOGUE, "口型不同步")
        assertNull(store.toggleResolved("non_existent_id", true))

        val resolved = store.toggleResolved(note.id, true)
        assertNotNull(resolved)
        assertTrue(resolved!!.resolved)
        assertTrue(resolved.resolvedAt > 0L)

        val reopened = store.toggleResolved(note.id, false)
        assertNotNull(reopened)
        assertFalse(reopened!!.resolved)
        assertEquals(0L, reopened.resolvedAt)

        val persisted = store.getNotesForShot("shot_1").single()
        assertFalse(persisted.resolved)
        assertEquals(0L, persisted.resolvedAt)
    }

    @Test
    fun `deleteNote and cascade deletions for shot episode and project`() = runBlocking {
        val (store, _) = newStore()

        val n1 = store.addNote("p1", "ep_1", "shot_1", ReviewIssueTag.ARTIFACT, "p1-ep1-s1-a")
        store.addNote("p1", "ep_1", "shot_1", ReviewIssueTag.OUTFIT, "p1-ep1-s1-b")
        store.addNote("p1", "ep_1", "shot_2", ReviewIssueTag.COMPOSITION, "p1-ep1-s2")
        store.addNote("p1", "ep_2", "shot_3", ReviewIssueTag.DIALOGUE, "p1-ep2-s3")
        store.addNote("p2", "ep_3", "shot_4", ReviewIssueTag.COMPOSITION, "p2-ep3-s4")

        assertTrue(store.deleteNote(n1.id))
        assertFalse(store.deleteNote(n1.id))
        assertEquals(1, store.getNotesForShot("shot_1").size)

        store.deleteNotesForShot("shot_1")
        assertTrue(store.getNotesForShot("shot_1").isEmpty())
        assertEquals(1, store.getNotesForEpisode("ep_1").size)

        store.deleteNotesForEpisode("ep_1")
        assertTrue(store.getNotesForEpisode("ep_1").isEmpty())
        assertEquals(1, store.getNotesForProject("p1").size)

        store.deleteNotesForProject("p1")
        assertTrue(store.getNotesForProject("p1").isEmpty())
        assertEquals(1, store.loadAll().size)
        assertEquals("p2", store.loadAll().single().projectId)
    }

    @Test
    fun `exportProjectNotesJson and mergeImportedNotesJson round-trip with deduplication`() = runBlocking {
        val (sourceStore, _) = newStore("source_notes.json")
        assertNull(sourceStore.exportProjectNotesJson("proj_empty"))

        val a = sourceStore.addNote("proj_1", "ep_1", "shot_1", ReviewIssueTag.ARTIFACT, "背景穿帮")
        val b = sourceStore.addNote("proj_1", "ep_1", "shot_2", ReviewIssueTag.DIALOGUE, "台词错别字")
        sourceStore.addNote("proj_2", "ep_2", "shot_9", ReviewIssueTag.OTHER, "其他项目批注")
        sourceStore.toggleResolved(b.id, true)

        val exportedJson = sourceStore.exportProjectNotesJson("proj_1")
        assertNotNull(exportedJson)

        val (targetStore, _) = newStore("target_notes.json")
        // 首次合入应导入 2 条
        val firstMerged = targetStore.mergeImportedNotesJson(exportedJson!!)
        assertEquals(2, firstMerged)
        assertEquals(setOf(a.id, b.id), targetStore.getNotesForProject("proj_1").map { it.id }.toSet())
        assertTrue(targetStore.getNotesForShot("shot_2").single().resolved)

        // 重复合入相同 JSON 应全部去重，返回 0
        val secondMerged = targetStore.mergeImportedNotesJson(exportedJson)
        assertEquals(0, secondMerged)
        assertEquals(2, targetStore.loadAll().size)

        // 混合已存在 ID、载荷内重复 ID 和一条新记录，只合入新记录 1 条
        val extraNote = ShotReviewNote(
            id = "note_imported_new",
            shotId = "shot_3",
            episodeId = "ep_1",
            projectId = "proj_1",
            tagId = "unknown_tag_value",
            comment = "  新增导入批注  ",
            resolved = false,
            createdAt = 123456L,
            resolvedAt = 0L
        )
        val mixedJson = ShotReviewNoteStore.encodeNotesJson(listOf(a, extraNote, extraNote))
        val thirdMerged = targetStore.mergeImportedNotesJson(mixedJson)
        assertEquals(1, thirdMerged)

        val importedPersisted = targetStore.getNotesForShot("shot_3").single()
        assertEquals("新增导入批注", importedPersisted.comment)
        assertEquals(ReviewIssueTag.OTHER, importedPersisted.tag)
        assertEquals(ReviewIssueTag.OTHER.id, importedPersisted.tagId)
    }

    @Test
    fun `corrupt json file cannot be overwritten or silently exported`() = runBlocking {
        val (store, file) = newStore("corrupt_notes.json")
        file.writeText("{ broken json [ not valid", Charsets.UTF_8)

        assertTrue(store.loadAll().isEmpty())
        assertTrue(store.getNotesForProject("proj_1").isEmpty())
        assertEquals(0, store.mergeImportedNotesJson("{ broken json"))
        assertTrue(ShotReviewNoteStore.parseNotesJson("not a json array").isEmpty())

        val original = file.readText(Charsets.UTF_8)
        assertTrue(runCatching {
            store.addNote("proj_1", "ep_1", "shot_1", ReviewIssueTag.COMPOSITION, "新批注")
        }.isFailure)
        assertTrue(runCatching { store.exportProjectNotesJson("proj_1") }.isFailure)
        assertEquals(original, file.readText(Charsets.UTF_8))
    }

    @Test
    fun `blank comment throws IllegalArgumentException`() = runBlocking {
        val (store, _) = newStore()

        val invalidComments = listOf("", "   ", "\t\n  ")
        for (invalid in invalidComments) {
            try {
                store.addNote("proj_1", "ep_1", "shot_1", ReviewIssueTag.ARTIFACT, invalid)
                fail("Expected IllegalArgumentException for blank comment")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun `reviewIssueTag fromId resolves case-insensitively and falls back to OTHER`() {
        assertEquals(ReviewIssueTag.ARTIFACT, ReviewIssueTag.fromId("artifact"))
        assertEquals(ReviewIssueTag.COMPOSITION, ReviewIssueTag.fromId(" COMPOSITION "))
        assertEquals(ReviewIssueTag.DIALOGUE, ReviewIssueTag.fromId("Dialogue"))
        assertEquals(ReviewIssueTag.OTHER, ReviewIssueTag.fromId(null))
        assertEquals(ReviewIssueTag.OTHER, ReviewIssueTag.fromId(""))
        assertEquals(ReviewIssueTag.OTHER, ReviewIssueTag.fromId("nonexistent"))
    }

    @Test
    fun `concurrent addNote writes preserve all notes safely`() = runBlocking {
        val (store, _) = newStore("concurrent_notes.json")

        val created = (1..20).map { index ->
            async {
                store.addNote(
                    projectId = "proj_concurrent",
                    episodeId = "ep_1",
                    shotId = "shot_$index",
                    tag = ReviewIssueTag.entries[index % ReviewIssueTag.entries.size],
                    comment = "并发批注 #$index"
                )
            }
        }.awaitAll()

        assertEquals(20, created.size)
        val loaded = store.getNotesForProject("proj_concurrent")
        assertEquals(20, loaded.size)
        assertEquals(created.map { it.id }.toSet(), loaded.map { it.id }.toSet())
    }
}
