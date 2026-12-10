package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryboardUndoRedoManagerTest {

    private fun sampleShot(
        id: String,
        episodeId: String = "ep_1",
        shotIndex: Int = 1,
        visualPrompt: String = "雨夜街头霓虹倒影",
        dialogue: String = "你终于来了。",
        scale: ShotScale = ShotScale.MS,
        cameraMovement: CameraMovement = CameraMovement.PUSH_IN
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = episodeId,
        projectId = "proj_1",
        shotIndex = shotIndex,
        scale = scale,
        cameraMovement = cameraMovement,
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        updatedAt = 1_700_000_000_000L
    )

    @Test
    fun `multi-step record undo redo roundtrip preserves steps and state`() {
        val manager = StoryboardUndoRedoManager()
        val epId = "ep_roundtrip"

        val initialState = manager.getState(epId)
        assertFalse(initialState.canUndo)
        assertFalse(initialState.canRedo)
        assertEquals(0, initialState.undoCount)
        assertEquals(0, initialState.redoCount)
        assertEquals("", initialState.nextUndoLabel)
        assertEquals("", initialState.nextRedoLabel)
        assertNull(manager.undo(epId))
        assertNull(manager.redo(epId))

        val s0 = listOf(sampleShot(id = "shot_1", episodeId = epId, dialogue = "初稿"))
        val s1 = listOf(sampleShot(id = "shot_1", episodeId = epId, dialogue = "一改"))
        val s2 = listOf(sampleShot(id = "shot_1", episodeId = epId, dialogue = "二改"))
        val s3 = listOf(
            sampleShot(id = "shot_1", episodeId = epId, dialogue = "二改"),
            sampleShot(id = "shot_2", episodeId = epId, shotIndex = 2, dialogue = "新增镜头")
        )

        val state1 = manager.recordEdit(epId, "修改台词 1", s0, s1)
        assertTrue(state1.canUndo)
        assertFalse(state1.canRedo)
        assertEquals(1, state1.undoCount)
        assertEquals("修改台词 1", state1.nextUndoLabel)

        manager.recordEdit(epId, "修改台词 2", s1, s2)
        val state3 = manager.recordEdit(epId, "新增分镜", s2, s3)
        assertEquals(3, state3.undoCount)
        assertEquals(0, state3.redoCount)
        assertEquals("新增分镜", state3.nextUndoLabel)
        assertEquals("", state3.nextRedoLabel)

        val undo3 = manager.undo(epId)
        assertNotNull(undo3)
        assertEquals("新增分镜", undo3!!.first.label)
        assertEquals(s2, undo3.first.beforeShots)
        assertEquals(s3, undo3.first.afterShots)
        assertEquals(2, undo3.second.undoCount)
        assertEquals(1, undo3.second.redoCount)
        assertEquals("修改台词 2", undo3.second.nextUndoLabel)
        assertEquals("新增分镜", undo3.second.nextRedoLabel)

        val undo2 = manager.undo(epId)!!
        assertEquals("修改台词 2", undo2.first.label)
        assertEquals(s1, undo2.first.beforeShots)

        val undo1 = manager.undo(epId)!!
        assertEquals("修改台词 1", undo1.first.label)
        assertEquals(s0, undo1.first.beforeShots)
        assertFalse(undo1.second.canUndo)
        assertTrue(undo1.second.canRedo)
        assertEquals(0, undo1.second.undoCount)
        assertEquals(3, undo1.second.redoCount)
        assertEquals("", undo1.second.nextUndoLabel)
        assertEquals("修改台词 1", undo1.second.nextRedoLabel)
        assertNull(manager.undo(epId))

        val redo1 = manager.redo(epId)!!
        assertEquals("修改台词 1", redo1.first.label)
        assertEquals(s1, redo1.first.afterShots)
        assertEquals(1, redo1.second.undoCount)
        assertEquals(2, redo1.second.redoCount)
        assertEquals("修改台词 1", redo1.second.nextUndoLabel)
        assertEquals("修改台词 2", redo1.second.nextRedoLabel)

        val redo2 = manager.redo(epId)!!
        assertEquals("修改台词 2", redo2.first.label)
        assertEquals(s2, redo2.first.afterShots)

        val redo3 = manager.redo(epId)!!
        assertEquals("新增分镜", redo3.first.label)
        assertEquals(s3, redo3.first.afterShots)
        assertTrue(redo3.second.canUndo)
        assertFalse(redo3.second.canRedo)
        assertEquals(3, redo3.second.undoCount)
        assertEquals(0, redo3.second.redoCount)
        assertNull(manager.redo(epId))
    }

    @Test
    fun `recording new edit after undo clears redo stack`() {
        val manager = StoryboardUndoRedoManager()
        val epId = "ep_clear_redo"

        val s0 = listOf(sampleShot(id = "shot_1", episodeId = epId, visualPrompt = "v0"))
        val s1 = listOf(sampleShot(id = "shot_1", episodeId = epId, visualPrompt = "v1"))
        val s2 = listOf(sampleShot(id = "shot_1", episodeId = epId, visualPrompt = "v2"))
        val s2Branch = listOf(sampleShot(id = "shot_1", episodeId = epId, visualPrompt = "v2_branch"))

        manager.recordEdit(epId, "步骤 1", s0, s1)
        manager.recordEdit(epId, "步骤 2", s1, s2)

        val afterUndo = manager.undo(epId)!!.second
        assertTrue(afterUndo.canRedo)
        assertEquals(1, afterUndo.redoCount)
        assertEquals("步骤 2", afterUndo.nextRedoLabel)

        val afterNewEdit = manager.recordEdit(epId, "分支步骤", s1, s2Branch)
        assertTrue(afterNewEdit.canUndo)
        assertFalse(afterNewEdit.canRedo)
        assertEquals(2, afterNewEdit.undoCount)
        assertEquals(0, afterNewEdit.redoCount)
        assertEquals("分支步骤", afterNewEdit.nextUndoLabel)
        assertEquals("", afterNewEdit.nextRedoLabel)
        assertNull(manager.redo(epId))
    }

    @Test
    fun `exceeding default 30 steps limit evicts oldest steps`() {
        val manager = StoryboardUndoRedoManager()
        val epId = "ep_limit"

        var current = listOf(sampleShot(id = "shot_1", episodeId = epId, visualPrompt = "init"))
        for (i in 1..35) {
            val next = listOf(sampleShot(id = "shot_1", episodeId = epId, visualPrompt = "v$i"))
            manager.recordEdit(epId, "步骤 $i", current, next)
            current = next
        }

        val state = manager.getState(epId)
        assertEquals(30, state.undoCount)
        assertEquals(0, state.redoCount)
        assertEquals("步骤 35", state.nextUndoLabel)

        val undoneLabels = mutableListOf<String>()
        while (true) {
            val result = manager.undo(epId) ?: break
            undoneLabels.add(result.first.label)
        }

        assertEquals(30, undoneLabels.size)
        assertEquals("步骤 35", undoneLabels.first())
        assertEquals("步骤 6", undoneLabels.last())
        assertFalse(undoneLabels.contains("步骤 1"))
        assertFalse(undoneLabels.contains("步骤 5"))
    }

    @Test
    fun `multiple episodes are completely isolated`() {
        val manager = StoryboardUndoRedoManager()

        val ep1Before = listOf(sampleShot(id = "s1", episodeId = "ep_1", dialogue = "A"))
        val ep1After = listOf(sampleShot(id = "s1", episodeId = "ep_1", dialogue = "B"))
        val ep2Before = listOf(sampleShot(id = "s2", episodeId = "ep_2", dialogue = "X"))
        val ep2After = listOf(sampleShot(id = "s2", episodeId = "ep_2", dialogue = "Y"))
        val ep2After2 = listOf(sampleShot(id = "s2", episodeId = "ep_2", dialogue = "Z"))

        manager.recordEdit("ep_1", "ep1_step1", ep1Before, ep1After)
        manager.recordEdit("ep_2", "ep2_step1", ep2Before, ep2After)
        manager.recordEdit("ep_2", "ep2_step2", ep2After, ep2After2)

        assertEquals(1, manager.getState("ep_1").undoCount)
        assertEquals(2, manager.getState("ep_2").undoCount)

        manager.undo("ep_1")
        assertEquals(0, manager.getState("ep_1").undoCount)
        assertEquals(1, manager.getState("ep_1").redoCount)
        assertEquals(2, manager.getState("ep_2").undoCount)
        assertEquals(0, manager.getState("ep_2").redoCount)

        manager.clearEpisode("ep_1")
        assertEquals(UndoRedoState(), manager.getState("ep_1"))
        assertEquals(2, manager.getState("ep_2").undoCount)
        assertEquals("ep2_step2", manager.getState("ep_2").nextUndoLabel)

        manager.clearAll()
        assertEquals(UndoRedoState(), manager.getState("ep_2"))
    }

    @Test
    fun `identical snapshots do not push step or clear redo stack`() {
        val manager = StoryboardUndoRedoManager()
        val epId = "ep_noop"

        val base = listOf(sampleShot(id = "shot_1", episodeId = epId, dialogue = "相同内容"))
        val identicalCopy = listOf(sampleShot(id = "shot_1", episodeId = epId, dialogue = "相同内容"))

        val noopState = manager.recordEdit(epId, "无效编辑", base, identicalCopy)
        assertFalse(noopState.canUndo)
        assertEquals(0, noopState.undoCount)

        val changed = listOf(sampleShot(id = "shot_1", episodeId = epId, dialogue = "已修改"))
        manager.recordEdit(epId, "有效编辑", base, changed)
        manager.undo(epId)

        val afterNoopWithRedo = manager.recordEdit(epId, "再次无效编辑", base, identicalCopy)
        assertEquals(0, afterNoopWithRedo.undoCount)
        assertEquals(1, afterNoopWithRedo.redoCount)
        assertTrue(afterNoopWithRedo.canRedo)
        assertEquals("有效编辑", afterNoopWithRedo.nextRedoLabel)

        // 验证快照防御性拷贝，外部列表修改不影响已入栈内容
        val mutableBefore = mutableListOf(sampleShot(id = "shot_1", episodeId = epId, dialogue = "前"))
        val mutableAfter = mutableListOf(sampleShot(id = "shot_1", episodeId = epId, dialogue = "后"))
        manager.recordEdit(epId, "防御性拷贝验证", mutableBefore, mutableAfter)
        mutableBefore.clear()
        mutableAfter.clear()

        val undone = manager.undo(epId)!!
        assertEquals(1, undone.first.beforeShots.size)
        assertEquals("前", undone.first.beforeShots.first().dialogue)
        assertEquals(1, undone.first.afterShots.size)
        assertEquals("后", undone.first.afterShots.first().dialogue)
    }
}
