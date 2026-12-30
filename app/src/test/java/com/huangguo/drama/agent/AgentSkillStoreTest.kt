package com.huangguo.drama.agent

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AgentSkillStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newRootDir(): File = File(tempFolder.root, "skills_${System.nanoTime()}")

    @Test
    fun init_createsAllBuiltInSkillsOnDiskWithYamlFrontmatter() {
        val root = newRootDir()
        val store = AgentSkillStore(root)
        assertFalse("构造 AgentSkillStore 时不应在主线程同步落盘", root.exists())

        val skills = store.listSkills()
        val expectedNames = listOf(
            AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE,
            AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT,
            AgentSkillStore.SKILL_DUAL_MODEL_ROUTING,
            AgentSkillStore.SKILL_CLOUD_SAFETY_TRANSLATION
        )

        assertEquals(expectedNames, skills.map { it.name })
        for (skill in skills) {
            assertTrue("内置标记应为 true: ${skill.name}", skill.builtIn)
            assertTrue("默认应启用: ${skill.name}", skill.enabled)
            assertTrue("标题不应为空: ${skill.name}", skill.title.isNotBlank())
            assertTrue("简介不应为空: ${skill.name}", skill.description.isNotBlank())
            assertTrue("正文不应为空: ${skill.name}", skill.body.isNotBlank())
            assertTrue("更新时间应大于 0: ${skill.name}", skill.updatedAtMs > 0L)

            val file = File(File(root, skill.name), AgentSkillStore.SKILL_FILE_NAME)
            assertTrue("SKILL.md 应已落盘: ${file.path}", file.isFile)
            val raw = file.readText(Charsets.UTF_8)
            assertTrue(raw.startsWith("---\n"))
            assertTrue(raw.contains("name: \"${skill.name}\""))
            assertTrue(raw.contains("title: "))
            assertTrue(raw.contains("description: "))
            assertTrue(raw.contains("enabled: true"))
        }
    }

    @Test
    fun reInit_preservesUserEditsAndDisabledStateOnBuiltInSkills() {
        val root = newRootDir()
        val firstStore = AgentSkillStore(root)

        val edited = firstStore.saveSkill(
            name = AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT,
            title = "自定义一致性核验标题",
            description = "含冒号: 与引号\"测试\"",
            body = "# 自定义核验正文\n1. 先查空文件。",
            enabled = false
        ).getOrThrow()
        assertTrue(edited.builtIn)
        assertFalse(edited.enabled)

        val reloadedStore = AgentSkillStore(root)
        val reloaded = reloadedStore.getSkill(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT)
        assertNotNull(reloaded)
        assertEquals("自定义一致性核验标题", reloaded?.title)
        assertEquals("含冒号: 与引号\"测试\"", reloaded?.description)
        assertEquals("# 自定义核验正文\n1. 先查空文件。", reloaded?.body)
        assertEquals(false, reloaded?.enabled)
        assertEquals(true, reloaded?.builtIn)
    }

    @Test
    fun crud_customSkillAndBuiltInProtectionAndReset() {
        val root = newRootDir()
        val store = AgentSkillStore(root)

        val created = store.saveSkill(
            name = "custom_lighting_guide",
            title = "电影布光指南: 暗调与逆光",
            description = "针对悬疑场景的\"低照度\"布光规范\\模板",
            body = "## 布光原则\n- 主光与轮廓光比例 3:1\n- 避免面部死黑",
            enabled = true
        ).getOrThrow()

        assertEquals("custom_lighting_guide", created.name)
        assertFalse(created.builtIn)
        assertTrue(created.enabled)

        val fetched = store.getSkill("custom_lighting_guide")
        assertNotNull(fetched)
        assertEquals(created.title, fetched?.title)
        assertEquals(created.description, fetched?.description)
        assertEquals(created.body, fetched?.body)
        assertEquals(false, fetched?.builtIn)

        val another = store.saveSkill(
            name = "alpha-dialogue-tune",
            title = "台词节奏优化",
            description = "压缩冗余旁白",
            body = "保持每句台词不超过 18 字。",
            enabled = true
        ).getOrThrow()
        assertEquals("alpha-dialogue-tune", another.name)

        // 内置技能按标准顺序排前，自定义技能按 name 升序排后
        val allNames = store.listSkills().map { it.name }
        assertEquals(6, allNames.size)
        assertEquals("alpha-dialogue-tune", allNames[4])
        assertEquals("custom_lighting_guide", allNames[5])

        // 空白正文应保存失败
        val blankBodyResult = store.saveSkill(
            name = "empty-body-skill",
            title = "空正文",
            description = "desc",
            body = "   \n\t  "
        )
        assertTrue(blankBodyResult.isFailure)

        // 删除内置技能必须被拒绝，且保留原文件
        val deleteBuiltInResult = store.deleteSkill(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE)
        assertTrue(deleteBuiltInResult.isFailure)
        assertTrue(deleteBuiltInResult.exceptionOrNull()?.message.orEmpty().contains("不可删除"))
        assertNotNull(store.getSkill(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE))

        // 删除自定义技能成功
        val deleted = store.deleteSkill("custom_lighting_guide").getOrThrow()
        assertTrue(deleted)
        assertNull(store.getSkill("custom_lighting_guide"))
        assertFalse(File(root, "custom_lighting_guide").exists())

        // 再次删除不存在的自定义技能返回 false
        assertFalse(store.deleteSkill("custom_lighting_guide").getOrThrow())

        // 修改并关闭内置技能后，可通过 resetBuiltInSkill 恢复默认
        val defaultBefore = AgentSkillStore.defaultBuiltInSkills()
            .first { it.name == AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT }
        store.saveSkill(
            name = AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT,
            title = "临时改动",
            description = "临时简介",
            body = "临时正文",
            enabled = false
        ).getOrThrow()

        val restored = store.resetBuiltInSkill(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT).getOrThrow()
        assertEquals(defaultBefore.title, restored.title)
        assertEquals(defaultBefore.description, restored.description)
        assertEquals(defaultBefore.body, restored.body)
        assertTrue(restored.enabled)
        assertTrue(restored.builtIn)

        // 非内置技能不能调用 resetBuiltInSkill
        assertTrue(store.resetBuiltInSkill("alpha-dialogue-tune").isFailure)
    }

    @Test
    fun setSkillEnabled_togglesAndPersistsState() {
        val root = newRootDir()
        val store = AgentSkillStore(root)

        val disabled = store.setSkillEnabled(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT, false).getOrThrow()
        assertFalse(disabled.enabled)
        assertFalse(store.getSkill(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT)?.enabled ?: true)

        val reEnabled = AgentSkillStore(root)
            .setSkillEnabled(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT, true)
            .getOrThrow()
        assertTrue(reEnabled.enabled)
        assertTrue(AgentSkillStore(root).getSkill(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT)?.enabled ?: false)

        assertTrue(store.setSkillEnabled("non-existent-skill", false).isFailure)
    }

    @Test
    fun pathTraversalAndInvalidSkillNames_areStrictlyRejected() {
        val root = newRootDir()
        val store = AgentSkillStore(root)

        val invalidNames = listOf(
            "",
            "a",
            "a".repeat(65),
            "..",
            ".hidden",
            "../escape",
            "../../etc/passwd",
            "nested/skill",
            "nested\\skill",
            "UpperCase",
            "with space",
            "with.dot",
            "skill\u0000name",
            "中文技能"
        )

        for (bad in invalidNames) {
            assertFalse("应判定为非法名称: $bad", AgentSkillStore.isValidSkillName(bad))
            assertNull("getSkill 应拒绝非法名称: $bad", store.getSkill(bad))
            assertTrue(
                "saveSkill 应拒绝非法名称: $bad",
                store.saveSkill(bad, "Title", "Desc", "Body").isFailure
            )
            assertTrue(
                "setSkillEnabled 应拒绝非法名称: $bad",
                store.setSkillEnabled(bad, false).isFailure
            )
            assertTrue(
                "deleteSkill 应拒绝非法名称: $bad",
                store.deleteSkill(bad).isFailure
            )
            assertTrue(
                "resetBuiltInSkill 应拒绝非法名称: $bad",
                store.resetBuiltInSkill(bad).isFailure
            )
        }

        // 边界合法名称（2 位与 64 位）应被接受
        assertTrue(AgentSkillStore.isValidSkillName("a1"))
        assertTrue(AgentSkillStore.isValidSkillName("a".repeat(64)))
        assertTrue(store.saveSkill("a1", "Min", "Desc", "Body").isSuccess)
        assertTrue(store.saveSkill("a".repeat(64), "Max", "Desc", "Body").isSuccess)

        // 确认未在根目录外逃逸创建文件
        assertFalse(File(tempFolder.root, "escape").exists())
    }

    @Test
    fun concurrentReadsWritesAndToggles_remainConsistentAndLeaveNoTmpFiles() {
        val root = newRootDir()
        val store = AgentSkillStore(root)
        val threadCount = 12
        val iterationsPerThread = 20
        val executor = Executors.newFixedThreadPool(threadCount)
        val startLatch = CountDownLatch(1)

        try {
            val tasks = (0 until threadCount).map { workerId ->
                Callable {
                    startLatch.await(5, TimeUnit.SECONDS)
                    val customName = "worker_${workerId}_skill"
                    for (step in 0 until iterationsPerThread) {
                        store.saveSkill(
                            name = customName,
                            title = "Worker $workerId Step $step",
                            description = "Concurrent test description $step",
                            body = "Body content for worker $workerId iteration $step",
                            enabled = (step % 2 == 0)
                        ).getOrThrow()

                        store.setSkillEnabled(customName, step % 3 != 0).getOrThrow()
                        val readBack = store.getSkill(customName)
                        assertNotNull(readBack)
                        assertEquals(customName, readBack?.name)

                        val list = store.listSkills()
                        assertTrue(list.size >= 2)

                        val catalog = store.buildActiveSkillsCatalogPrompt(maxChars = 1200)
                        assertTrue(catalog.length <= 1200)
                    }
                    true
                }
            }

            val futures = tasks.map { executor.submit(it) }
            startLatch.countDown()
            for (future in futures) {
                assertTrue(future.get(30, TimeUnit.SECONDS))
            }

            val finalSkills = store.listSkills()
            assertEquals(AgentSkillStore.defaultBuiltInSkills().size + threadCount, finalSkills.size)

            // 确认原子写入未遗留任何 .tmp 临时文件
            val leftoverTmp = root.walkTopDown().filter { it.isFile && it.name.endsWith(".tmp") }.toList()
            assertTrue("不应遗留临时文件: $leftoverTmp", leftoverTmp.isEmpty())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun buildActiveSkillsCatalogPrompt_respectsEnabledFilterAndMaxCharsTruncation() {
        val root = newRootDir()
        val store = AgentSkillStore(root)

        val fullCatalog = store.buildActiveSkillsCatalogPrompt()
        assertTrue(fullCatalog.contains("load_skill"))
        assertTrue(fullCatalog.contains(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE))
        assertTrue(fullCatalog.contains(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT))
        assertTrue(fullCatalog.length <= AgentSkillStore.DEFAULT_CATALOG_MAX_CHARS)

        // 禁用一个内置技能后，不应出现在目录中
        store.setSkillEnabled(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT, false).getOrThrow()
        val filteredCatalog = store.buildActiveSkillsCatalogPrompt()
        assertFalse(filteredCatalog.contains(AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT))
        assertTrue(filteredCatalog.contains(AgentSkillStore.SKILL_NOVEL_TO_COMIC_PIPELINE))

        // 全部禁用时返回空串
        for (skill in store.listSkills()) {
            store.setSkillEnabled(skill.name, false).getOrThrow()
        }
        assertEquals("", store.buildActiveSkillsCatalogPrompt())

        // 重新启用并写入大量长描述技能，验证严格截断不超过 maxChars
        for (skill in store.listSkills()) {
            store.setSkillEnabled(skill.name, true).getOrThrow()
        }
        for (i in 1..25) {
            store.saveSkill(
                name = "extra_skill_${i.toString().padStart(2, '0')}",
                title = "扩展影视技能 $i",
                description = "这是第 $i 个用于测试系统提示词目录长度上限与安全截断机制的详细描述文案，确保总字符数严格受控。",
                body = "执行步骤 $i",
                enabled = true
            ).getOrThrow()
        }

        val capped400 = store.buildActiveSkillsCatalogPrompt(maxChars = 400)
        assertTrue("目录不应为空", capped400.isNotEmpty())
        assertTrue("目录长度 ${capped400.length} 超出 400", capped400.length <= 400)
        assertTrue("截断时应带省略提示", capped400.contains("截断"))

        val capped40 = store.buildActiveSkillsCatalogPrompt(maxChars = 40)
        assertTrue("极小上限长度 ${capped40.length} 超出 40", capped40.length <= 40)
        assertEquals("", store.buildActiveSkillsCatalogPrompt(maxChars = 0))
        assertEquals("", store.buildActiveSkillsCatalogPrompt(maxChars = -10))
    }

    @Test
    fun agentSkill_isKotlinxSerializable() {
        val skill = AgentSkill(
            name = "serial_check",
            title = "序列化校验",
            description = "验证 kotlinx.serialization",
            body = "# 正文",
            enabled = true,
            builtIn = false,
            updatedAtMs = 1700000000000L
        )
        val encoded = Json.encodeToString(AgentSkill.serializer(), skill)
        val decoded = Json.decodeFromString(AgentSkill.serializer(), encoded)
        assertEquals(skill, decoded)
    }
}
