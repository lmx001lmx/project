package com.huangguo.drama.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentComicSkillTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newRootDir(): File = File(tempFolder.root, "comic_skills_${System.nanoTime()}")

    @Test
    fun init_autoInitializesNovelToComicPipelineSkillEnabledByDefault() {
        assertEquals("novel-to-comic-pipeline", AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE)

        val root = newRootDir()
        val store = AgentSkillStore(root)

        val skill = store.getSkill(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE)
        assertNotNull("内置漫画流水线技能应自动初始化", skill)
        requireNotNull(skill)

        assertEquals(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE, skill.name)
        assertEquals("全自动小说转漫画流水线", skill.title)
        assertEquals(
            "将小说章节改编为竖屏条漫或传统页漫的标准作业流：涵盖画风与角色锁脸、分格编排、并行出图、矢量气泡零费用微调与 PDF/CBZ 导出。",
            skill.description
        )
        assertTrue("内置标记应为 true", skill.builtIn)
        assertTrue("默认应为启用状态", skill.enabled)
        assertTrue("更新时间应大于 0", skill.updatedAtMs > 0L)

        val skillFile = File(File(root, AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE), AgentSkillStore.SKILL_FILE_NAME)
        assertTrue("SKILL.md 应已落盘", skillFile.isFile)
        val raw = skillFile.readText(Charsets.UTF_8)
        assertTrue(raw.startsWith("---\n"))
        assertTrue(raw.contains("name: \"${AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE}\""))
        assertTrue(raw.contains("enabled: true"))

        val listedNames = store.listSkills().map { it.name }
        assertTrue("listSkills 应包含内置漫画流水线技能", AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE in listedNames)

        val catalog = store.buildActiveSkillsCatalogPrompt()
        assertTrue("启用技能目录应包含 novel-to-comic-pipeline", catalog.contains(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE))
        assertTrue("启用技能目录应包含中文标题", catalog.contains("全自动小说转漫画流水线"))

        val deleteResult = store.deleteSkill(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE)
        assertTrue("内置漫画技能不可删除", deleteResult.isFailure)
    }

    @Test
    fun body_referencesAllSixComicToolsAndMandatoryGuardrails() {
        val store = AgentSkillStore(newRootDir())
        val skill = requireNotNull(store.getSkill(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE))
        val body = skill.body

        val requiredTools = listOf(
            "list_comic_chapters",
            "adapt_comic_chapter",
            "render_comic_panels",
            "edit_comic_panel_bubbles",
            "regenerate_comic_panel",
            "export_comic_chapter"
        )
        for (toolName in requiredTools) {
            assertTrue("技能正文缺少工具引用: $toolName", body.contains(toolName))
        }

        assertTrue("正文应强调生图严禁包含文字/对话框并走矢量气泡", body.contains("矢量气泡") && body.contains("严禁包含"))
        assertTrue("正文应强调 0 费用修改气泡、严禁为改字重绘", body.contains("0 费用") && body.contains("重绘"))
        assertTrue("正文应强调单格定点重绘、禁止整话重跑", body.contains("定点重绘") && body.contains("禁止整话重跑"))
    }

    @Test
    fun resetBuiltInSkill_restoresEditedAndDisabledNovelToComicPipelineSkill() {
        val root = newRootDir()
        val store = AgentSkillStore(root)

        val factoryDefault = AgentSkillStore.defaultBuiltInSkills()
            .first { it.name == AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE }

        val edited = store.saveSkill(
            name = AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE,
            title = "临时漫画标题",
            description = "临时漫画简介",
            body = "# 临时正文\n仅用于测试重置恢复。",
            enabled = false
        ).getOrThrow()

        assertEquals("临时漫画标题", edited.title)
        assertFalse(edited.enabled)
        assertTrue(edited.builtIn)

        val reloadedBeforeReset = AgentSkillStore(root).getSkill(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE)
        assertNotNull(reloadedBeforeReset)
        assertEquals("临时漫画标题", reloadedBeforeReset?.title)
        assertEquals(false, reloadedBeforeReset?.enabled)

        val restored = store.resetBuiltInSkill(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE).getOrThrow()
        assertEquals(factoryDefault.title, restored.title)
        assertEquals(factoryDefault.description, restored.description)
        assertEquals(factoryDefault.body, restored.body)
        assertTrue("重置后应恢复为默认启用", restored.enabled)
        assertTrue("重置后应保持内置标记", restored.builtIn)

        val reloadedAfterReset = AgentSkillStore(root).getSkill(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE)
        assertNotNull(reloadedAfterReset)
        assertEquals(factoryDefault.title, reloadedAfterReset?.title)
        assertEquals(factoryDefault.description, reloadedAfterReset?.description)
        assertEquals(factoryDefault.body, reloadedAfterReset?.body)
        assertEquals(true, reloadedAfterReset?.enabled)
        assertEquals(true, reloadedAfterReset?.builtIn)
    }
}
