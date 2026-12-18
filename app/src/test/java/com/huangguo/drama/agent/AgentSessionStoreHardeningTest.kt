package com.huangguo.drama.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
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
import java.nio.file.Files

class AgentSessionStoreHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val rawJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
    }

    @Test
    fun atomicWrite_leavesNoTempFilesAndSerializesConcurrentWritesAcrossInstances() = runTest {
        val filesDir = tempFolder.newFolder("atomic_concurrent")
        val storeA = AgentSessionStore(filesDir)
        val storeB = AgentSessionStore(filesDir)

        val jobs = (1..16).map { index ->
            async(Dispatchers.IO) {
                val store = if (index % 2 == 0) storeA else storeB
                val sessionId = "sess_shared_${index % 4}"
                val attachment = store.saveAttachedNovelText(
                    sessionId = sessionId,
                    title = "卷$index",
                    novelText = "正文内容-$index".repeat(20)
                )
                store.saveSession(
                    AgentSessionState(
                        sessionId = sessionId,
                        projectId = "proj_${index % 4}",
                        projectTitle = "并发测试项目 $index",
                        messages = listOf(
                            AgentChatMessage(
                                id = "m_$index",
                                role = AgentMessageRole.USER,
                                content = "第 $index 次写入"
                            )
                        ),
                        attachedNovelFilePath = attachment.absolutePath,
                        updatedAtMs = 10_000L + index
                    )
                )
            }
        }
        jobs.awaitAll()

        val summaries = storeA.listSessionSummaries()
        assertEquals(4, summaries.size)
        for (summary in summaries) {
            val loaded = storeB.loadSession(summary.sessionId)
            assertNotNull(loaded)
            assertEquals(1, loaded?.messages?.size)
        }

        val sessionsDir = File(filesDir, AgentSessionStore.SESSIONS_DIR_NAME)
        val attachmentsDir = File(sessionsDir, AgentSessionStore.ATTACHMENTS_DIR_NAME)
        val leftoverSessionTmp = sessionsDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        val leftoverAttachmentTmp = attachmentsDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue(leftoverSessionTmp.isEmpty())
        assertTrue(leftoverAttachmentTmp.isEmpty())
    }

    @Test
    fun corruptedSessionJson_quarantinesToCorruptBackupWithoutCrashingOrOverwriting() = runTest {
        val filesDir = tempFolder.newFolder("corrupt_recovery")
        val store = AgentSessionStore(filesDir)

        store.saveSession(
            AgentSessionState(
                sessionId = "sess_healthy",
                projectId = "proj_ok",
                projectTitle = "正常会话",
                messages = listOf(
                    AgentChatMessage(id = "m1", role = AgentMessageRole.USER, content = "你好")
                ),
                updatedAtMs = 5_000L
            )
        )

        val sessionsDir = File(filesDir, AgentSessionStore.SESSIONS_DIR_NAME)
        val badFile = File(sessionsDir, "sess_broken.json")
        val firstBadPayload = """{"sessionId":"sess_broken","messages":[{truncated"""
        badFile.writeText(firstBadPayload, Charsets.UTF_8)

        val emptyFile = File(sessionsDir, "sess_empty.json")
        emptyFile.writeText("   ", Charsets.UTF_8)

        assertNull(store.loadSession("sess_broken"))
        assertFalse(badFile.exists())

        val firstBackups = sessionsDir.listFiles().orEmpty()
            .filter { it.name.startsWith("sess_broken.json.") && it.name.endsWith(".corrupt") }
        assertEquals(1, firstBackups.size)
        assertEquals(firstBadPayload, firstBackups.first().readText(Charsets.UTF_8))

        val summaries = store.listSessionSummaries()
        assertEquals(1, summaries.size)
        assertEquals("sess_healthy", summaries.first().sessionId)
        assertFalse(emptyFile.exists())
        val emptyBackups = sessionsDir.listFiles().orEmpty()
            .filter { it.name.startsWith("sess_empty.json.") && it.name.endsWith(".corrupt") }
        assertEquals(1, emptyBackups.size)

        // Second corruption of the same session ID must not silently overwrite the first .corrupt backup
        val secondBadPayload = "not-json-at-all-second-time"
        badFile.writeText(secondBadPayload, Charsets.UTF_8)
        assertNull(store.loadSession("sess_broken"))

        val allBrokenBackups = sessionsDir.listFiles().orEmpty()
            .filter { it.name.startsWith("sess_broken.json.") && it.name.endsWith(".corrupt") }
        assertEquals(2, allBrokenBackups.size)
        val backupContents = allBrokenBackups.map { it.readText(Charsets.UTF_8) }.toSet()
        assertEquals(setOf(firstBadPayload, secondBadPayload), backupContents)

        // Subsequent clean save still works while preserving .corrupt backups
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_broken",
                projectId = "proj_recovered",
                projectTitle = "恢复后会话",
                updatedAtMs = 6_000L
            )
        )
        val recovered = store.loadSession("sess_broken")
        assertNotNull(recovered)
        assertEquals("恢复后会话", recovered?.projectTitle)
    }

    @Test
    fun loadSession_normalizesInterruptedStateAndPersistsToDisk() = runTest {
        val filesDir = tempFolder.newFolder("normalize_persist")
        val store = AgentSessionStore(filesDir)

        val sessionsDir = File(filesDir, AgentSessionStore.SESSIONS_DIR_NAME).apply { mkdirs() }
        val crashedState = AgentSessionState(
            sessionId = "sess_crashed",
            projectId = "proj_crashed",
            projectTitle = "中断恢复测试",
            messages = listOf(
                AgentChatMessage(
                    id = "m_assistant",
                    role = AgentMessageRole.ASSISTANT,
                    content = "正在生成分镜",
                    toolInvocations = listOf(
                        AgentToolInvocation(
                            id = "inv_done",
                            toolName = "import_novel_text",
                            displayTitle = "导入原著",
                            status = ToolCallStatus.SUCCEEDED,
                            summary = "导入完成",
                            finishedAtMs = 1_000L
                        ),
                        AgentToolInvocation(
                            id = "inv_running",
                            toolName = "generate_chapter_storyboard",
                            displayTitle = "生成分镜",
                            status = ToolCallStatus.RUNNING
                        ),
                        AgentToolInvocation(
                            id = "inv_pending",
                            toolName = "generate_chapter_videos",
                            displayTitle = "渲染视频",
                            status = ToolCallStatus.PENDING
                        )
                    )
                )
            ),
            isRunning = true,
            approvalPolicy = AgentApprovalPolicy(budgetCapCny = -88.0),
            spentCny = -12.0,
            updatedAtMs = 9_000L
        )
        val sessionFile = File(sessionsDir, "sess_crashed.json")
        sessionFile.writeText(
            rawJson.encodeToString(AgentSessionState.serializer(), crashedState),
            Charsets.UTF_8
        )

        val loaded = store.loadSession("sess_crashed")
        assertNotNull(loaded)
        assertFalse(loaded?.isRunning ?: true)
        assertEquals(0.0, loaded?.approvalPolicy?.budgetCapCny ?: -1.0, 0.001)
        assertEquals(0.0, loaded?.spentCny ?: -1.0, 0.001)

        val loadedInvocations = loaded?.messages?.firstOrNull()?.toolInvocations.orEmpty()
        assertEquals(3, loadedInvocations.size)
        assertEquals(ToolCallStatus.SUCCEEDED, loadedInvocations[0].status)
        assertEquals(ToolCallStatus.FAILED, loadedInvocations[1].status)
        assertEquals(ToolCallStatus.FAILED, loadedInvocations[2].status)

        // Verify normalized state was persisted back to disk immediately
        val persistedRaw = rawJson.decodeFromString(
            AgentSessionState.serializer(),
            sessionFile.readText(Charsets.UTF_8)
        )
        assertFalse(persistedRaw.isRunning)
        assertEquals(0.0, persistedRaw.approvalPolicy.budgetCapCny, 0.001)
        assertEquals(0.0, persistedRaw.spentCny, 0.001)
        val persistedInvocations = persistedRaw.messages.first().toolInvocations
        assertEquals(ToolCallStatus.SUCCEEDED, persistedInvocations[0].status)
        assertEquals(ToolCallStatus.FAILED, persistedInvocations[1].status)
        assertEquals(ToolCallStatus.FAILED, persistedInvocations[2].status)
    }

    @Test
    fun deleteSession_cleansPrivateAttachmentAndNeverDeletesExternalPath() = runTest {
        val filesDir = tempFolder.newFolder("delete_attachment_guard")
        val store = AgentSessionStore(filesDir)

        val privateAttachment = store.saveAttachedNovelText(
            sessionId = "sess_private",
            title = "雪中悍刀行",
            novelText = "私有附件正文内容"
        )
        assertTrue(privateAttachment.isFile)
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_private",
                projectTitle = "私有附件会话",
                attachedNovelFilePath = privateAttachment.absolutePath,
                updatedAtMs = 1_000L
            )
        )

        val externalFile = tempFolder.newFile("external_user_novel.txt")
        externalFile.writeText("外部用户原著文件，绝不能被误删", Charsets.UTF_8)
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_external",
                projectTitle = "外部路径会话",
                attachedNovelFilePath = externalFile.absolutePath,
                updatedAtMs = 2_000L
            )
        )

        val sessionsDir = File(filesDir, AgentSessionStore.SESSIONS_DIR_NAME)
        val attachmentsDir = File(sessionsDir, AgentSessionStore.ATTACHMENTS_DIR_NAME)
        val outsideViaTraversal = File(sessionsDir, "outside_by_traversal.txt")
        outsideViaTraversal.writeText("路径穿越测试文件", Charsets.UTF_8)
        val traversalPath = File(attachmentsDir, "../outside_by_traversal.txt").path
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_traversal",
                projectTitle = "路径穿越会话",
                attachedNovelFilePath = traversalPath,
                updatedAtMs = 3_000L
            )
        )

        assertTrue(store.deleteSession("sess_private"))
        assertNull(store.loadSession("sess_private"))
        assertFalse(privateAttachment.exists())

        assertTrue(store.deleteSession("sess_external"))
        assertNull(store.loadSession("sess_external"))
        assertTrue(externalFile.exists())

        assertTrue(store.deleteSession("sess_traversal"))
        assertNull(store.loadSession("sess_traversal"))
        assertTrue(outsideViaTraversal.exists())
    }

    @Test
    fun deleteSessions_batchDeletesValidTargetsAndCleansOnlyUnreferencedPrivateAttachments() = runTest {
        val filesDir = tempFolder.newFolder("batch_delete")
        val store = AgentSessionStore(filesDir)

        val attachmentA = store.saveAttachedNovelText("sess_1", "小说A", "内容A")
        val sharedAttachmentB = store.saveAttachedNovelText("sess_2", "小说B", "内容B")
        val externalFile = tempFolder.newFile("external_batch.txt")
        externalFile.writeText("外部文件", Charsets.UTF_8)

        store.saveSession(
            AgentSessionState(
                sessionId = "sess_1",
                projectTitle = "会话1",
                attachedNovelFilePath = attachmentA.absolutePath,
                updatedAtMs = 1_000L
            )
        )
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_2",
                projectTitle = "会话2",
                attachedNovelFilePath = sharedAttachmentB.absolutePath,
                updatedAtMs = 2_000L
            )
        )
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_3",
                projectTitle = "会话3",
                attachedNovelFilePath = sharedAttachmentB.absolutePath,
                updatedAtMs = 3_000L
            )
        )
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_4",
                projectTitle = "会话4",
                attachedNovelFilePath = externalFile.absolutePath,
                updatedAtMs = 4_000L
            )
        )

        val firstBatch = store.deleteSessions(
            listOf("sess_1", "sess_2", "non_existent", "sess_1", "   ")
        )
        assertEquals(setOf("sess_1", "sess_2"), firstBatch)
        assertNull(store.loadSession("sess_1"))
        assertNull(store.loadSession("sess_2"))
        assertFalse(attachmentA.exists())
        // Still referenced by sess_3, must remain intact
        assertTrue(sharedAttachmentB.exists())

        val remainingIds = store.listSessionSummaries().map { it.sessionId }
        assertEquals(listOf("sess_4", "sess_3"), remainingIds)

        val secondBatch = store.deleteSessions(listOf("sess_3", "sess_4"))
        assertEquals(setOf("sess_3", "sess_4"), secondBatch)
        assertFalse(sharedAttachmentB.exists())
        assertTrue(externalFile.exists())
        assertTrue(store.listSessionSummaries().isEmpty())
    }

    @Test
    fun deleteSession_doesNotDeleteAttachmentThroughSymlinkedPrivateDirectory() = runTest {
        val filesDir = tempFolder.newFolder("attachment_symlink_guard")
        val store = AgentSessionStore(filesDir)
        val sessionsDir = File(filesDir, AgentSessionStore.SESSIONS_DIR_NAME).apply { mkdirs() }
        val attachmentsDir = File(sessionsDir, AgentSessionStore.ATTACHMENTS_DIR_NAME)
        val externalDir = tempFolder.newFolder("external_attachment_target")
        val externalFile = File(externalDir, "novel.txt").apply { writeText("外部附件内容", Charsets.UTF_8) }
        Files.createSymbolicLink(attachmentsDir.toPath(), externalDir.toPath())

        store.saveSession(
            AgentSessionState(
                sessionId = "sess_symlink_attachment",
                attachedNovelFilePath = File(attachmentsDir, externalFile.name).absolutePath
            )
        )

        assertTrue(store.deleteSession("sess_symlink_attachment"))
        assertTrue("符号链接目录之外的附件必须保留", externalFile.isFile)
        assertEquals("外部附件内容", externalFile.readText(Charsets.UTF_8))
    }

    @Test
    fun legacyBudgetDoesNotTakePriorityOverPendingComicConfirmation() = runTest {
        val filesDir = tempFolder.newFolder("legacy_approval_preview")
        val dir = File(filesDir, AgentSessionStore.SESSIONS_DIR_NAME).apply { mkdirs() }
        val store = AgentSessionStore(filesDir)
        val legacy = AgentSessionState(
            sessionId = "old_budget",
            pendingApproval = AgentApprovalRequest("budget", ApprovalKind.BUDGET_LIMIT, "预算", "旧版"),
            spentCny = 12.0,
            updatedAtMs = 2_000L
        )
        File(dir, "old_budget.json").writeText(rawJson.encodeToString(AgentSessionState.serializer(), legacy))
        store.saveSession(
            AgentSessionState(
                sessionId = "comic_confirmation",
                pendingApproval = AgentApprovalRequest("replace", ApprovalKind.COMIC_MUTATION, "覆盖漫画", "确认覆盖"),
                updatedAtMs = 1_000L
            )
        )

        val summaries = store.listSessionSummaries()
        assertEquals("old_budget", summaries.first().sessionId)
        assertFalse(summaries.first().hasPendingApproval)
        assertEquals("comic_confirmation", summaries.single { it.hasPendingApproval }.sessionId)
        val restored = requireNotNull(store.loadSession("old_budget"))
        assertNull(restored.pendingApproval)
        assertEquals(12.0, restored.spentCny, 0.0)
    }

    @Test
    fun listSessionSummaries_sortsByUpdatedAtDescAndPopulatesMetadata() = runTest {
        val filesDir = tempFolder.newFolder("summary_sorting")
        val store = AgentSessionStore(filesDir)

        store.saveSession(
            AgentSessionState(
                sessionId = "sess_oldest",
                projectId = "p1",
                projectTitle = "最早项目",
                messages = listOf(
                    AgentChatMessage(id = "m1", role = AgentMessageRole.USER, content = "第一条")
                ),
                updatedAtMs = 1_000L
            )
        )
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_newest",
                projectId = "p2",
                projectTitle = "最新项目",
                messages = listOf(
                    AgentChatMessage(id = "m2", role = AgentMessageRole.USER, content = "开始制作"),
                    AgentChatMessage(id = "m3", role = AgentMessageRole.ASSISTANT, content = "已完成第1集分镜")
                ),
                pendingApproval = AgentApprovalRequest(
                    id = "apr_1",
                    kind = ApprovalKind.CHARACTER_PORTRAITS,
                    title = "确认定妆照",
                    description = "请确认主角造型"
                ),
                updatedAtMs = 5_000L
            )
        )
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_mid_b",
                projectId = "p3",
                projectTitle = "中间项目B",
                messages = emptyList(),
                updatedAtMs = 3_000L
            )
        )
        store.saveSession(
            AgentSessionState(
                sessionId = "sess_mid_a",
                projectId = "p4",
                projectTitle = "中间项目A",
                messages = listOf(
                    AgentChatMessage(id = "m4", role = AgentMessageRole.USER, content = "A消息")
                ),
                updatedAtMs = 3_000L
            )
        )

        val summaries = store.listSessionSummaries()
        assertEquals(
            listOf("sess_newest", "sess_mid_a", "sess_mid_b", "sess_oldest"),
            summaries.map { it.sessionId }
        )

        val newest = summaries.first()
        assertEquals("p2", newest.projectId)
        assertEquals("最新项目", newest.projectTitle)
        assertEquals(2, newest.messageCount)
        assertEquals("已完成第1集分镜", newest.lastMessagePreview)
        assertTrue(newest.hasPendingApproval)
        assertEquals(5_000L, newest.updatedAtMs)

        // Backward-compatible alias returns identical result
        assertEquals(summaries, store.listSessions())
    }
}
