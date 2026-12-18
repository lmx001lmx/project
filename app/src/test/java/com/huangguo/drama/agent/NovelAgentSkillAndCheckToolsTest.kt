package com.huangguo.drama.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NovelAgentSkillAndCheckToolsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private class InMemorySkillBackend : AgentSkillBackend {
        private val skills = linkedMapOf(
            "cinema_storyboard_guide" to SkillDocument(
                name = "cinema_storyboard_guide",
                displayName = "16:9 电影分镜指南",
                description = "规范 16:9 电影构图与景别切换",
                markdownContent = "# 16:9 电影分镜指南\n- 禁止竖屏构图\n- 保持轴线一致",
                enabled = true,
                builtIn = true,
                tags = listOf("storyboard", "cinema")
            ),
            "legacy_vertical_style" to SkillDocument(
                name = "legacy_vertical_style",
                displayName = "旧版竖屏模板",
                description = "已停用的竖屏短剧工作流",
                markdownContent = "# 旧版竖屏模板",
                enabled = false,
                builtIn = false,
                tags = listOf("legacy")
            )
        )

        override suspend fun listSkills(includeDisabled: Boolean): List<SkillCatalogEntry> =
            skills.values
                .filter { includeDisabled || it.enabled }
                .map { doc ->
                    SkillCatalogEntry(
                        name = doc.name,
                        displayName = doc.displayName,
                        description = doc.description,
                        enabled = doc.enabled,
                        builtIn = doc.builtIn,
                        tags = doc.tags
                    )
                }

        override suspend fun loadSkill(name: String): SkillDocument? = skills[name]

        override suspend fun saveSkill(input: SkillSaveInput): SkillDocument {
            val saved = SkillDocument(
                name = input.name,
                displayName = input.displayName,
                description = input.description,
                markdownContent = input.markdownContent,
                enabled = input.enabled,
                builtIn = false,
                tags = input.tags
            )
            skills[input.name] = saved
            return saved
        }
    }

    @Test
    fun overwritingCustomSkillRequiresMatchingConfirmationAndPreservesOriginalUntilApproved() = runTest {
        val backend = InMemorySkillBackend()
        val tools = NovelAgentSkillAndCheckTools(skillBackend = backend)
        val args = buildJsonObject {
            put("name", "legacy_vertical_style")
            put("description", "更新说明")
            put("markdown_content", "新正文")
        }
        val original = backend.loadSkill("legacy_vertical_style")
        val paused = tools.executeTool("save_skill", args, "p")
        assertEquals(ApprovalKind.SKILL_OVERWRITE, paused.approvalRequest?.kind)
        assertEquals(original, backend.loadSkill("legacy_vertical_style"))
        val scope = json.parseToJsonElement(paused.payloadJson).jsonObject.str("skill_scope")
        var consumed = false
        val saved = tools.executeTool("save_skill", args, "p", context = ToolExecutionContext(
            sessionId = "s", projectId = "p", approvalPolicy = AgentApprovalPolicy(), spentCny = 0.0,
            approvedSkillScope = scope, onConsumeSkillApproval = { consumed = true }
        ))
        assertTrue(saved.succeeded)
        assertNull(saved.approvalRequest)
        assertTrue(consumed)
        assertEquals("新正文", backend.loadSkill("legacy_vertical_style")?.markdownContent)
        val stale = tools.executeTool("save_skill", args, "p", context = ToolExecutionContext(
            sessionId = "s", projectId = "p", approvalPolicy = AgentApprovalPolicy(), spentCny = 0.0,
            approvedSkillScope = scope
        ))
        assertNotNull(stale.approvalRequest)
    }

    @Test
    fun toolDeclarations_exposeSixValidOpenAiSchemas() {
        val tools = NovelAgentSkillAndCheckTools()
        val declarations = tools.toolDeclarations()
        val specs = tools.toolSpecs()

        assertEquals(6, declarations.size)
        assertEquals(6, specs.size)

        val expectedNames = setOf(
            NovelAgentSkillAndCheckTools.TOOL_LIST_SKILLS,
            NovelAgentSkillAndCheckTools.TOOL_LOAD_SKILL,
            NovelAgentSkillAndCheckTools.TOOL_SAVE_SKILL,
            NovelAgentSkillAndCheckTools.TOOL_PREFLIGHT_CHECK_PRODUCTION,
            NovelAgentSkillAndCheckTools.TOOL_INSPECT_EPISODE_QUALITY,
            NovelAgentSkillAndCheckTools.TOOL_REGENERATE_SHOT_MEDIA
        )

        val actualNames = mutableSetOf<String>()
        declarations.forEach { decl ->
            assertEquals("function", decl["type"]?.jsonPrimitive?.contentOrNull)
            val fn = decl["function"]?.jsonObject
            assertNotNull(fn)
            val name = fn?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
            val description = fn?.get("description")?.jsonPrimitive?.contentOrNull.orEmpty()
            val parameters = fn?.get("parameters")?.jsonObject

            assertTrue(name.isNotBlank())
            assertTrue(description.isNotBlank())
            assertNotNull(parameters)
            assertEquals("object", parameters?.get("type")?.jsonPrimitive?.contentOrNull)
            assertTrue(parameters?.get("properties") is JsonObject)

            actualNames.add(name)
        }
        assertEquals(expectedNames, actualNames)

        val regenDecl = declarations.first {
            it["function"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ==
                NovelAgentSkillAndCheckTools.TOOL_REGENERATE_SHOT_MEDIA
        }
        val regenParams = regenDecl["function"]?.jsonObject?.get("parameters")?.jsonObject
        val requiredFields = regenParams?.get("required")?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()
        assertEquals(listOf("shot_id", "media_type"), requiredFields)

        val mediaTypeEnum = regenParams?.get("properties")?.jsonObject
            ?.get("media_type")?.jsonObject
            ?.get("enum")?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()
        assertEquals(listOf("image"), mediaTypeEnum)
    }

    @Test
    fun handlesTool_routesOnlySixExtendedTools() {
        val tools = NovelAgentSkillAndCheckTools()

        assertTrue(tools.handlesTool("list_skills"))
        assertTrue(tools.handlesTool("load_skill"))
        assertTrue(tools.handlesTool("save_skill"))
        assertTrue(tools.handlesTool("preflight_check_production"))
        assertTrue(tools.handlesTool("inspect_episode_quality"))
        assertTrue(tools.handlesTool("regenerate_shot_media"))

        assertFalse(tools.handlesTool("get_project_status"))
        assertFalse(tools.handlesTool("compose_chapter_video"))
        assertFalse(tools.handlesTool(""))
        assertFalse(tools.handlesTool("non_existent_tool"))
    }

    @Test
    fun skillTools_listLoadAndSaveRoundTrip() = runTest {
        val backend = InMemorySkillBackend()
        val tools = NovelAgentSkillAndCheckTools(skillBackend = backend)

        val listAll = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_LIST_SKILLS,
            arguments = buildJsonObject {},
            projectId = "proj_1"
        )
        assertTrue(listAll.succeeded)
        val listAllJson = json.parseToJsonElement(listAll.payloadJson).jsonObject
        assertEquals(2, listAllJson["count"]?.jsonPrimitive?.intOrNull)
        assertEquals(1, listAllJson["enabled_count"]?.jsonPrimitive?.intOrNull)

        val listEnabledOnly = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_LIST_SKILLS,
            arguments = buildJsonObject { put("include_disabled", false) },
            projectId = "proj_1"
        )
        assertTrue(listEnabledOnly.succeeded)
        val enabledJson = json.parseToJsonElement(listEnabledOnly.payloadJson).jsonObject
        assertEquals(1, enabledJson["count"]?.jsonPrimitive?.intOrNull)

        val saveRes = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_SAVE_SKILL,
            arguments = buildJsonObject {
                put("name", "wuxia_fight_choreography")
                put("display_name", "武侠打斗镜头编排")
                put("description", "武侠动作戏的节奏、运镜与光影规范")
                put("markdown_content", "# 武侠打斗\n1. 先定远景交代空间\n2. 关键招式切特写")
                put("enabled", true)
                put(
                    "tags",
                    buildJsonArray {
                        add(JsonPrimitive("action"))
                        add(JsonPrimitive("wuxia"))
                    }
                )
            },
            projectId = "proj_1"
        )
        assertTrue(saveRes.succeeded)
        val saveJson = json.parseToJsonElement(saveRes.payloadJson).jsonObject
        assertEquals(true, saveJson["saved"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("wuxia_fight_choreography", saveJson["name"]?.jsonPrimitive?.contentOrNull)

        val loadRes = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_LOAD_SKILL,
            arguments = buildJsonObject { put("name", "wuxia_fight_choreography") },
            projectId = "proj_1"
        )
        assertTrue(loadRes.succeeded)
        val loadJson = json.parseToJsonElement(loadRes.payloadJson).jsonObject
        assertEquals("武侠打斗镜头编排", loadJson["display_name"]?.jsonPrimitive?.contentOrNull)
        assertTrue(
            loadJson["markdown_content"]?.jsonPrimitive?.contentOrNull.orEmpty().contains("先定远景")
        )
        assertEquals(2, (loadJson["tags"] as? JsonArray)?.size)
    }

    @Test
    fun longSkillPagesPreserveMarkdownWithinSharedTurnBudget() = runTest {
        val backend = InMemorySkillBackend()
        val tools = NovelAgentSkillAndCheckTools(skillBackend = backend)
        val body = "# 技能\n" + "场景🌧\n\"对白\"".repeat(8_000) + "尾声"
        backend.saveSkill(SkillSaveInput("long", "长技能", "说明", body))
        val read = StringBuilder()
        do {
            val result = tools.executeTool("load_skill", buildJsonObject {
                put("name", "long")
                put("offset", read.length)
            }, "p", pageBudgetChars = 8_000)
            assertTrue(result.succeeded)
            assertTrue(result.payloadJson.length < 8_500)
            val page = json.parseToJsonElement(result.payloadJson).jsonObject
            val part = page.str("markdown_content")
            assertTrue(part.isNotEmpty() && !part.last().isHighSurrogate())
            read.append(part)
            assertEquals(read.length.takeIf { it < body.length }, page.int("next_offset"))
        } while (read.length < body.length)
        assertEquals(body, read.toString())
    }

    @Test
    fun qualityTools_preflightAndEpisodeInspectionReturnStructuredReports() = runTest {
        var capturedPreflightProjectId = ""
        var capturedInspectArgs: Triple<String, String?, Int?>? = null

        val tools = NovelAgentSkillAndCheckTools.fromCallbacks(
            preflightCheck = { pid ->
                capturedPreflightProjectId = pid
                PreflightCheckSnapshot(
                    passed = false,
                    summary = "发现 1 项阻塞配置问题",
                    items = listOf(
                        PreflightCheckEntry(
                            category = "model_slot",
                            name = "VIDEO 槽位密钥",
                            status = "FAIL",
                            detail = "未配置视频模型 API Key",
                            blocking = true
                        ),
                        PreflightCheckEntry(
                            category = "storage",
                            name = "本地可用空间",
                            status = "PASS",
                            detail = "剩余 6.4 GB",
                            blocking = false
                        )
                    ),
                    recommendations = listOf("请在模型设置中为视频渲染槽位配置有效 API Key")
                )
            },
            inspectEpisodeQuality = { pid, epId, chNum ->
                capturedInspectArgs = Triple(pid, epId, chNum)
                EpisodeQualitySnapshot(
                    episodeId = epId ?: "ep_ch1",
                    chapterNumber = chNum ?: 1,
                    episodeTitle = "第一章 雪夜孤城",
                    passed = false,
                    score = 72,
                    totalShots = 8,
                    completedShots = 6,
                    missingKeyframeShotIds = listOf("shot_3"),
                    failedShotIds = listOf("shot_7"),
                    exportedComicPath = "/tmp/page.pdf",
                    exportedComicValid = epId == "ch_ok",
                    pendingPanelIds = listOf("shot_3", "shot_7"),
                    summary = "第 1 章尚有 2 个镜头未就绪，漫画待重新导出",
                    issues = listOf("shot_3 缺失画面", "shot_7 渲染失败"),
                    repairSuggestions = listOf("重绘 shot_3 与 shot_7")
                )
            }
        )

        val preflightRes = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_PREFLIGHT_CHECK_PRODUCTION,
            arguments = buildJsonObject {},
            projectId = "proj_snow"
        )
        assertTrue(preflightRes.succeeded)
        assertEquals("proj_snow", capturedPreflightProjectId)
        val preflightJson = json.parseToJsonElement(preflightRes.payloadJson).jsonObject
        assertEquals(false, preflightJson["passed"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(1, preflightJson["blocking_issue_count"]?.jsonPrimitive?.intOrNull)
        assertEquals(2, preflightJson["items"]?.jsonArray?.size)

        val inspectRes = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_INSPECT_EPISODE_QUALITY,
            arguments = buildJsonObject { put("chapter_number", 1) },
            projectId = "proj_snow"
        )
        assertTrue(inspectRes.succeeded)
        assertEquals(Triple("proj_snow", null, 1), capturedInspectArgs)
        assertTrue(inspectRes.artifactPaths.isEmpty())

        val inspectJson = json.parseToJsonElement(inspectRes.payloadJson).jsonObject
        assertFalse("exported_video_valid" in inspectJson)
        assertFalse("exported_comic_path" in inspectJson)
        assertEquals(false, inspectJson["exported_comic_valid"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(8, inspectJson["total_panels"]?.jsonPrimitive?.intOrNull)
        assertEquals(6, inspectJson["completed_panels"]?.jsonPrimitive?.intOrNull)
        assertEquals(listOf("shot_3", "shot_7"), inspectJson["pending_panel_ids"]?.jsonArray?.map { it.jsonPrimitive.content })
        assertEquals(listOf("shot_7"), inspectJson["failed_panel_ids"]?.jsonArray?.map { it.jsonPrimitive.content })
        val byId = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_INSPECT_EPISODE_QUALITY,
            arguments = buildJsonObject { put("chapter_id", "ch_ok") },
            projectId = "proj_snow"
        )
        assertTrue(byId.succeeded)
        assertEquals(Triple("proj_snow", "ch_ok", null), capturedInspectArgs)
        assertEquals(listOf("/tmp/page.pdf"), byId.artifactPaths)
        val chapterJson = json.parseToJsonElement(byId.payloadJson).jsonObject
        assertEquals("ch_ok", chapterJson["chapter_id"]?.jsonPrimitive?.content)
        assertEquals("/tmp/page.pdf", chapterJson["exported_comic_path"]?.jsonPrimitive?.content)
        val conflict = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_INSPECT_EPISODE_QUALITY,
            arguments = buildJsonObject {
                put("chapter_id", "ch_ok")
                put("episode_id", "different")
            },
            projectId = "proj_snow"
        )
        assertFalse(conflict.succeeded)
        assertEquals(false, inspectJson["passed"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(72, inspectJson["score"]?.jsonPrimitive?.intOrNull)
        assertEquals(
            listOf("shot_3"),
            inspectJson["missing_keyframe_shot_ids"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
        )
        assertEquals(
            listOf("shot_7"),
            inspectJson["failed_shot_ids"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
        )
    }

    @Test
    fun regenerateShotMedia_handlesImageVideoAndPromptOverride() = runTest {
        var lastPromptOverride: String? = null
        var lastForceNewSubmit: Boolean? = null

        val tools = NovelAgentSkillAndCheckTools.fromCallbacks(
            regenerateShotMedia = { _, shotId, mediaType, promptOverride, forceNewSubmit ->
                lastPromptOverride = promptOverride
                lastForceNewSubmit = forceNewSubmit
                if (mediaType == NovelAgentSkillAndCheckTools.MEDIA_TYPE_IMAGE) {
                    ShotRegenerationOutcome(
                        succeeded = true,
                        shotId = shotId,
                        mediaType = mediaType,
                        outputPath = "/tmp/keyframes/$shotId.png",
                        summary = "分镜 $shotId 首帧图已重绘",
                        promptApplied = !promptOverride.isNullOrBlank()
                    )
                } else {
                    ShotRegenerationOutcome(
                        succeeded = true,
                        shotId = shotId,
                        mediaType = mediaType,
                        outputPath = "/tmp/shots/$shotId.mp4",
                        summary = "分镜 $shotId 视频已重绘",
                        promptApplied = !promptOverride.isNullOrBlank()
                    )
                }
            }
        )

        val imgRes = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_REGENERATE_SHOT_MEDIA,
            arguments = buildJsonObject {
                put("shot_id", "shot_3")
                put("media_type", "image")
                put("prompt_override", "雪夜古城门特写，35mm 胶片冷色调")
            },
            projectId = "proj_snow"
        )
        assertTrue(imgRes.succeeded)
        assertEquals("雪夜古城门特写，35mm 胶片冷色调", lastPromptOverride)
        assertEquals(true, lastForceNewSubmit)
        assertEquals(listOf("/tmp/keyframes/shot_3.png"), imgRes.artifactPaths)

        val videoRes = tools.executeTool(
            toolName = NovelAgentSkillAndCheckTools.TOOL_REGENERATE_SHOT_MEDIA,
            arguments = buildJsonObject {
                put("shot_id", "shot_7")
                put("media_type", "VIDEO")
                put("force_new_submit", false)
            },
            projectId = "proj_snow"
        )
        assertFalse(videoRes.succeeded)
        assertTrue(videoRes.summary.contains("image"))

        val converted = imgRes.toAgentToolExecutionResult()
        assertTrue(converted.ok)
        assertEquals(imgRes.artifactPaths, converted.artifactPaths)
    }

    @Test
    fun parameterValidationAndFallbackErrors_returnFailedResultsGracefully() = runTest {
        val tools = NovelAgentSkillAndCheckTools(
            skillBackend = InMemorySkillBackend(),
            qualityBackend = object : AgentQualityBackend {
                override suspend fun preflightCheck(projectId: String): PreflightCheckSnapshot =
                    PreflightCheckSnapshot(passed = true, summary = "ok", items = emptyList())

                override suspend fun inspectEpisodeQuality(
                    projectId: String,
                    episodeId: String?,
                    chapterNumber: Int?
                ): EpisodeQualitySnapshot = EpisodeQualitySnapshot(
                    episodeId = episodeId ?: "ep_1",
                    passed = true
                )
            },
            shotRegenerator = object : ShotMediaRegenerator {
                override suspend fun regenerateShotMedia(
                    projectId: String,
                    shotId: String,
                    mediaType: String,
                    promptOverride: String?,
                    forceNewSubmit: Boolean
                ): ShotRegenerationOutcome = ShotRegenerationOutcome(
                    succeeded = false,
                    shotId = shotId,
                    mediaType = mediaType,
                    errorMessage = "上游接口超时"
                )
            }
        )

        val unknownTool = tools.executeTool("unknown_x", buildJsonObject {}, "proj_1")
        assertFalse(unknownTool.succeeded)

        val loadBlankName = tools.executeTool("load_skill", buildJsonObject { put("name", "  ") }, "proj_1")
        assertFalse(loadBlankName.succeeded)

        val loadNotFound = tools.executeTool("load_skill", buildJsonObject { put("name", "missing_skill") }, "proj_1")
        assertFalse(loadNotFound.succeeded)

        val saveMissingContent = tools.executeTool(
            "save_skill",
            buildJsonObject {
                put("name", "test_skill")
                put("description", "desc")
            },
            "proj_1"
        )
        assertFalse(saveMissingContent.succeeded)

        val inspectMissingProject = tools.executeTool(
            "inspect_episode_quality",
            buildJsonObject { put("chapter_number", 1) },
            ""
        )
        assertFalse(inspectMissingProject.succeeded)

        val inspectMissingChapter = tools.executeTool(
            "inspect_episode_quality",
            buildJsonObject {},
            "proj_1"
        )
        assertFalse(inspectMissingChapter.succeeded)

        val inspectInvalidChapter = tools.executeTool(
            "inspect_episode_quality",
            buildJsonObject { put("chapter_number", 0) },
            "proj_1"
        )
        assertFalse(inspectInvalidChapter.succeeded)

        val regenBadMediaType = tools.executeTool(
            "regenerate_shot_media",
            buildJsonObject {
                put("shot_id", "shot_1")
                put("media_type", "audio")
            },
            "proj_1"
        )
        assertFalse(regenBadMediaType.succeeded)

        val regenMissingShotId = tools.executeTool(
            "regenerate_shot_media",
            buildJsonObject {
                put("shot_id", buildJsonArray { add(JsonPrimitive("wrong_type")) })
                put("media_type", "image")
            },
            "proj_1"
        )
        assertFalse(regenMissingShotId.succeeded)

        val regenUpstreamFailure = tools.executeTool(
            "regenerate_shot_media",
            buildJsonObject {
                put("shot_id", "shot_1")
                put("media_type", "image")
            },
            "proj_1"
        )
        assertFalse(regenUpstreamFailure.succeeded)
        assertTrue(regenUpstreamFailure.summary.contains("上游接口超时"))

        val unconfiguredTools = NovelAgentSkillAndCheckTools()
        assertFalse(unconfiguredTools.executeTool("list_skills", buildJsonObject {}, "proj_1").succeeded)
        assertFalse(unconfiguredTools.executeTool("preflight_check_production", buildJsonObject {}, "proj_1").succeeded)
        assertFalse(
            unconfiguredTools.executeTool(
                "regenerate_shot_media",
                buildJsonObject {
                    put("shot_id", "shot_1")
                    put("media_type", "image")
                },
                "proj_1"
            ).succeeded
        )
    }

    @Test
    fun executeTool_rethrowsCancellationExceptionAndCatchesRegularException() = runTest {
        val cancellingTools = NovelAgentSkillAndCheckTools.fromCallbacks(
            listSkills = { throw CancellationException("cancelled by caller") }
        )

        try {
            cancellingTools.executeTool("list_skills", buildJsonObject {}, "proj_1")
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        val failingTools = NovelAgentSkillAndCheckTools.fromCallbacks(
            preflightCheck = { throw IllegalStateException("disk probe failed") }
        )
        val result = failingTools.executeTool("preflight_check_production", buildJsonObject {}, "proj_1")
        assertFalse(result.succeeded)
        assertTrue(result.summary.contains("disk probe failed"))
    }
}
