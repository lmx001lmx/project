package com.huangguo.drama.agent

import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
data class AgentSkill(
    val name: String,
    val title: String,
    val description: String,
    val body: String,
    val enabled: Boolean = true,
    val builtIn: Boolean = false,
    val updatedAtMs: Long = 0L
)

/**
 * 小说转视频总脑 Agent 的技能仓库（SKILL.md 文件持久化 + 内置默认技能管理）。
 *
 * 目录结构：`<skillsRootDir>/<skill-name>/SKILL.md`，采用 YAML frontmatter + Markdown 正文格式。
 * 所有读写操作通过对象锁串行化，并通过临时文件 + 原子重命名防止并发写入损坏。
 */
class AgentSkillStore(
    private val skillsRootDir: File
) {
    private val lock = Any()

    init {
        synchronized(lock) {
            ensureBuiltInSkillsInitializedLocked()
        }
    }

    /**
     * 列出当前全部技能（内置技能按标准流水线顺序排在前面，自定义技能按 name 升序排列）。
     */
    fun listSkills(): List<AgentSkill> = synchronized(lock) {
        ensureBuiltInSkillsInitializedLocked()
        val dirs = skillsRootDir.listFiles { file -> file.isDirectory } ?: return@synchronized emptyList()
        val loadedByName = LinkedHashMap<String, AgentSkill>()
        for (dir in dirs) {
            val dirName = dir.name
            if (!isValidSkillName(dirName)) continue
            val skillFile = File(dir, SKILL_FILE_NAME)
            if (!skillFile.isFile) continue
            val parsed = runCatching { readSkillFileLocked(dirName, skillFile) }.getOrNull() ?: continue
            loadedByName[parsed.name] = parsed
        }

        val orderedBuiltIns = BUILT_IN_SKILL_ORDER.mapNotNull { name -> loadedByName.remove(name) }
        val sortedCustoms = loadedByName.values.sortedBy { it.name }
        orderedBuiltIns + sortedCustoms
    }

    /**
     * 按唯一标识读取单个技能；若名称非法或技能不存在则返回 null。
     */
    fun getSkill(name: String): AgentSkill? = synchronized(lock) {
        if (!isValidSkillName(name)) return@synchronized null
        ensureBuiltInSkillsInitializedLocked()
        val skillFile = resolveSkillFileLocked(name) ?: return@synchronized null
        if (!skillFile.isFile) return@synchronized null
        runCatching { readSkillFileLocked(name, skillFile) }.getOrNull()
    }

    /**
     * 新增或更新技能并原子落盘为 `SKILL.md`。
     */
    fun saveSkill(
        name: String,
        title: String,
        description: String,
        body: String,
        enabled: Boolean = true
    ): Result<AgentSkill> = synchronized(lock) {
        runCatching {
            validateSkillNameOrThrow(name)
            ensureBuiltInSkillsInitializedLocked()

            val normalizedBody = body.trim()
            require(normalizedBody.isNotEmpty()) { "技能正文不能为空" }

            val normalizedTitle = title.trim().ifEmpty { name }
            val normalizedDescription = description.trim()
            val skillFile = resolveSkillFileLocked(name)
                ?: throw IllegalArgumentException("非法的技能路径：$name")

            val skill = AgentSkill(
                name = name,
                title = normalizedTitle,
                description = normalizedDescription,
                body = normalizedBody,
                enabled = enabled,
                builtIn = name in BUILT_IN_SKILL_MAP,
                updatedAtMs = System.currentTimeMillis()
            )
            writeSkillFileAtomicallyLocked(skillFile, skill)
            val diskTs = skillFile.lastModified().takeIf { it > 0L } ?: skill.updatedAtMs
            skill.copy(updatedAtMs = diskTs)
        }
    }

    /**
     * 启用或禁用指定技能。
     */
    fun setSkillEnabled(name: String, enabled: Boolean): Result<AgentSkill> = synchronized(lock) {
        runCatching {
            validateSkillNameOrThrow(name)
            ensureBuiltInSkillsInitializedLocked()

            val skillFile = resolveSkillFileLocked(name)
                ?: throw IllegalArgumentException("非法的技能路径：$name")
            if (!skillFile.isFile) {
                throw NoSuchElementException("未找到技能：$name")
            }

            val existing = readSkillFileLocked(name, skillFile)
            val updated = existing.copy(
                enabled = enabled,
                builtIn = name in BUILT_IN_SKILL_MAP,
                updatedAtMs = System.currentTimeMillis()
            )
            writeSkillFileAtomicallyLocked(skillFile, updated)
            val diskTs = skillFile.lastModified().takeIf { it > 0L } ?: updated.updatedAtMs
            updated.copy(updatedAtMs = diskTs)
        }
    }

    /**
     * 删除用户自定义技能；内置技能不可删除（仅允许关闭），会返回失败结果。
     */
    fun deleteSkill(name: String): Result<Boolean> = synchronized(lock) {
        runCatching {
            validateSkillNameOrThrow(name)
            ensureBuiltInSkillsInitializedLocked()

            if (name in BUILT_IN_SKILL_MAP) {
                throw IllegalStateException("内置技能「$name」不可删除，仅允许关闭")
            }

            val skillDir = resolveSkillDirLocked(name)
                ?: throw IllegalArgumentException("非法的技能路径：$name")
            if (!skillDir.exists()) {
                return@runCatching false
            }
            skillDir.deleteRecursively()
        }
    }

    /**
     * 将单个内置技能恢复为出厂默认标题、简介、正文与启用状态。
     */
    fun resetBuiltInSkill(name: String): Result<AgentSkill> = synchronized(lock) {
        runCatching {
            validateSkillNameOrThrow(name)
            val defaultSkill = BUILT_IN_SKILL_MAP[name]
                ?: throw IllegalArgumentException("「$name」不是内置技能，无法恢复默认")
            val skillFile = resolveSkillFileLocked(name)
                ?: throw IllegalArgumentException("非法的技能路径：$name")

            val restored = defaultSkill.copy(updatedAtMs = System.currentTimeMillis())
            writeSkillFileAtomicallyLocked(skillFile, restored)
            val diskTs = skillFile.lastModified().takeIf { it > 0L } ?: restored.updatedAtMs
            restored.copy(updatedAtMs = diskTs)
        }
    }

    /**
     * 构造注入 Agent 总脑 System Prompt 的已启用技能目录。
     * 无启用技能或 `maxChars <= 0` 时返回空串；超出 `maxChars` 时安全截断。
     */
    fun buildActiveSkillsCatalogPrompt(maxChars: Int = DEFAULT_CATALOG_MAX_CHARS): String {
        if (maxChars <= 0) return ""
        val activeSkills = listSkills().filter { it.enabled && it.body.isNotBlank() }
        if (activeSkills.isEmpty()) return ""

        val header = buildString {
            append("## 可用 Agent 技能目录\n")
            append("当当前任务匹配以下任一技能时，请先调用 `load_skill(name=\"<技能名>\")` 读取完整执行规范后再行动：\n")
        }

        if (header.length >= maxChars) {
            return header.take(maxChars)
        }

        val sb = StringBuilder(minOf(maxChars, 1024))
        sb.append(header)

        for (index in activeSkills.indices) {
            val skill = activeSkills[index]
            val line = buildString {
                append("- `").append(skill.name).append("`（").append(skill.title).append("）")
                if (skill.description.isNotBlank()) {
                    append("：").append(skill.description.replace('\n', ' ').trim())
                }
                append("\n")
            }

            val hasMoreAfterCurrent = index < activeSkills.lastIndex
            val reserveForNotice = if (hasMoreAfterCurrent) TRUNCATION_NOTICE.length else 0
            if (sb.length + line.length + reserveForNotice <= maxChars) {
                sb.append(line)
            } else {
                val remaining = maxChars - sb.length
                if (remaining >= TRUNCATION_NOTICE.length) {
                    sb.append(TRUNCATION_NOTICE)
                } else if (remaining > 0) {
                    sb.append(TRUNCATION_NOTICE.take(remaining))
                }
                break
            }
        }

        return sb.toString().trimEnd().take(maxChars)
    }

    private fun ensureBuiltInSkillsInitializedLocked() {
        if (!skillsRootDir.exists()) {
            skillsRootDir.mkdirs()
        }
        for (builtIn in defaultBuiltInSkills()) {
            val skillFile = resolveSkillFileLocked(builtIn.name) ?: continue
            if (!skillFile.isFile) {
                writeSkillFileAtomicallyLocked(
                    skillFile,
                    builtIn.copy(updatedAtMs = System.currentTimeMillis())
                )
            }
        }
    }

    private fun resolveSkillDirLocked(name: String): File? {
        if (!isValidSkillName(name)) return null
        val rootCanonical = skillsRootDir.canonicalFile
        val dirCanonical = File(rootCanonical, name).canonicalFile
        if (dirCanonical.parentFile != rootCanonical) return null
        return dirCanonical
    }

    private fun resolveSkillFileLocked(name: String): File? {
        val dir = resolveSkillDirLocked(name) ?: return null
        val fileCanonical = File(dir, SKILL_FILE_NAME).canonicalFile
        if (fileCanonical.parentFile != dir) return null
        return fileCanonical
    }

    private fun readSkillFileLocked(expectedName: String, file: File): AgentSkill {
        val raw = file.readText(Charsets.UTF_8)
        val parsed = parseSkillMarkdown(raw, fallbackName = expectedName)
        return parsed.copy(
            name = expectedName,
            builtIn = expectedName in BUILT_IN_SKILL_MAP,
            updatedAtMs = file.lastModified().takeIf { it > 0L } ?: 0L
        )
    }

    private fun writeSkillFileAtomicallyLocked(target: File, skill: AgentSkill) {
        val parent = target.parentFile ?: throw IllegalStateException("无法确定技能目录：${target.path}")
        if (!parent.exists()) {
            parent.mkdirs()
        }
        val content = formatSkillMarkdown(skill)
        val tmp = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (err: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            throw err
        }
    }

    private fun validateSkillNameOrThrow(name: String) {
        require(isValidSkillName(name)) {
            "技能名称非法「$name」：仅允许 2~64 位小写字母、数字、下划线或连字符（[a-z0-9_-]{2,64}）"
        }
    }

    internal fun formatSkillMarkdown(skill: AgentSkill): String = buildString {
        append("---\n")
        append("name: ").append(encodeYamlScalar(skill.name)).append('\n')
        append("title: ").append(encodeYamlScalar(skill.title)).append('\n')
        append("description: ").append(encodeYamlScalar(skill.description)).append('\n')
        append("enabled: ").append(skill.enabled).append('\n')
        append("---\n\n")
        append(skill.body.trimEnd())
        append('\n')
    }

    internal fun parseSkillMarkdown(raw: String, fallbackName: String): AgentSkill {
        val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split('\n')

        var parsedName = fallbackName
        var parsedTitle = fallbackName
        var parsedDescription = ""
        var parsedEnabled = true
        var body = normalized.trim()

        if (lines.isNotEmpty() && lines[0].trim() == FRONTMATTER_DELIMITER) {
            var closingIndex = -1
            for (i in 1 until lines.size) {
                if (lines[i].trim() == FRONTMATTER_DELIMITER) {
                    closingIndex = i
                    break
                }
            }
            if (closingIndex > 0) {
                for (i in 1 until closingIndex) {
                    val line = lines[i].trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val colonIdx = line.indexOf(':')
                    if (colonIdx <= 0) continue
                    val key = line.substring(0, colonIdx).trim()
                    val rawVal = line.substring(colonIdx + 1).trim()
                    when (key) {
                        "name" -> {
                            val decoded = decodeYamlScalar(rawVal).trim()
                            if (decoded.isNotEmpty()) parsedName = decoded
                        }
                        "title" -> {
                            val decoded = decodeYamlScalar(rawVal).trim()
                            if (decoded.isNotEmpty()) parsedTitle = decoded
                        }
                        "description" -> {
                            parsedDescription = decodeYamlScalar(rawVal).trim()
                        }
                        "enabled" -> {
                            parsedEnabled = parseYamlBoolean(decodeYamlScalar(rawVal), defaultValue = true)
                        }
                    }
                }
                body = lines.drop(closingIndex + 1).joinToString("\n").trim()
            }
        }

        return AgentSkill(
            name = parsedName,
            title = parsedTitle.ifBlank { parsedName },
            description = parsedDescription,
            body = body,
            enabled = parsedEnabled,
            builtIn = fallbackName in BUILT_IN_SKILL_MAP,
            updatedAtMs = 0L
        )
    }

    private fun encodeYamlScalar(value: String): String {
        val escaped = buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
        }
        return "\"$escaped\""
    }

    private fun decodeYamlScalar(raw: String): String {
        if (raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"')) {
            val inner = raw.substring(1, raw.length - 1)
            val out = StringBuilder(inner.length)
            var i = 0
            while (i < inner.length) {
                val ch = inner[i]
                if (ch == '\\' && i + 1 < inner.length) {
                    when (val next = inner[i + 1]) {
                        '\\' -> out.append('\\')
                        '"' -> out.append('"')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        else -> out.append(next)
                    }
                    i += 2
                } else {
                    out.append(ch)
                    i += 1
                }
            }
            return out.toString()
        }
        if (raw.length >= 2 && raw.startsWith('\'') && raw.endsWith('\'')) {
            return raw.substring(1, raw.length - 1).replace("''", "'")
        }
        return raw
    }

    private fun parseYamlBoolean(value: String, defaultValue: Boolean): Boolean =
        when (value.trim().lowercase()) {
            "true", "yes", "on", "1" -> true
            "false", "no", "off", "0" -> false
            else -> defaultValue
        }

    companion object {
        const val SKILL_FILE_NAME = "SKILL.md"
        const val DEFAULT_CATALOG_MAX_CHARS = 3200

        const val SKILL_NOVEL_TO_CINEMA_PIPELINE = "novel-to-cinema-pipeline"
        const val SKILL_CHARACTER_CONSISTENCY_AUDIT = "character-consistency-audit"
        const val SKILL_CINEMATIC_STORYBOARD_POLISH = "cinematic-storyboard-polish"
        const val SKILL_EPISODE_QUALITY_GATE = "episode-quality-gate"
        const val SKILL_NOVEL_TO_COMIC_PIPELINE = "novel-to-comic-pipeline"

        private const val FRONTMATTER_DELIMITER = "---"
        private const val TRUNCATION_NOTICE = "...（更多技能已省略，请按需检索）"

        private val SKILL_NAME_REGEX = Regex("^[a-z0-9_-]{2,64}$")

        private val BUILT_IN_SKILL_ORDER = listOf(
            SKILL_NOVEL_TO_CINEMA_PIPELINE,
            SKILL_CHARACTER_CONSISTENCY_AUDIT,
            SKILL_CINEMATIC_STORYBOARD_POLISH,
            SKILL_EPISODE_QUALITY_GATE,
            SKILL_NOVEL_TO_COMIC_PIPELINE
        )

        private val BUILT_IN_SKILLS: List<AgentSkill> = listOf(
            AgentSkill(
                name = SKILL_NOVEL_TO_CINEMA_PIPELINE,
                title = "全自动小说转电影流水线",
                description = "从原著解析、故事圣经与角色定妆、视觉一致性核验、项目画幅电影分镜、首尾帧生图、视频渲染、情感配音到成片合成与质检的端到端标准作业流。",
                body = """
                    # 全自动小说转电影流水线

                    执行长篇小说影视化任务时，严格按以下 8 阶段顺序推进，每阶段确认产物就绪后再进入下一阶段：

                    1. **工程盘点与原著解析**：先调用 `get_project_status` 盘点当前章节、角色与资产进度；新文本先调用 `import_novel_text` 导入，再通过 `read_chapter_source` 通读目标章节原文，禁止凭空脑补剧情。
                    2. **设定集与角色定妆**：调用 `build_story_bible` 增量采样并报告未覆盖章节，按需继续提炼世界观、人物档案、服装道具与美术基调；随后调用 `generate_character_portraits` 生成主要角色定妆照，并在触发人物审批门控时等待用户确认。
                    3. **视觉一致性前置检查**：对关键角色定妆照与核心场景概念图调用 `inspect_visual_consistency`，确保五官、发型、服饰与年代设定严格一致，不合格立即重绘。
                    4. **项目画幅电影分镜与忠实度校验**：调用 `adapt_chapter_storyboard` 按项目画幅拆解并自动核验分镜。若仍有遗漏请暂停制作并让用户复核；已审稿不得再次改编。
                    5. **首尾帧关键画面生成**：调用 `generate_chapter_keyframes` 生成各镜关键首帧/尾帧，保持同一场景内色调、光线方向与服装连贯。
                    6. **视频镜头渲染**：调用 `generate_chapter_videos` 执行图生视频/首尾帧渲染，优先保障主角特写与动作镜头的运动自然度与物理连贯性。
                    7. **情感配音与声画对齐**：调用 `generate_chapter_voiceover` 生成分角色情感对白与旁白音轨，核对语速、停顿与镜头时长匹配。
                    8. **成片合成与最终质检**：调用 `compose_chapter_video` 合成单集（多集连播时再调用 `merge_long_film`），并配合 `episode-quality-gate` 技能完成坏帧排查与定点自愈。
                """.trimIndent(),
                enabled = true,
                builtIn = true
            ),
            AgentSkill(
                name = SKILL_CHARACTER_CONSISTENCY_AUDIT,
                title = "角色定妆与多镜一致性核验规范",
                description = "利用视觉质检工具核查角色定妆照与跨镜头外观一致性，并制定分级重绘与提示词收敛策略。",
                body = """
                    # 角色定妆与多镜一致性核验规范

                    在定妆照生成与分镜首帧产出后，按以下规则执行视觉一致性审计：

                    1. **核验维度清单**：调用 `inspect_visual_consistency` 时，在 `expected_description` 中明确列出：性别与年龄段、面部特征与发型发色、核心服饰款式与主配色、标志性配饰/伤疤/道具、时代与画风基调。
                    2. **定妆照基准锁定**：每个核心角色必须先通过定妆照审核，再进入批量分镜生图；若角色存在多套换装，需在设定集中按场景拆分独立造型锚点。
                    3. **失败分级与重试策略**：
                       - **轻度偏差**（光影偏色、构图略偏）：保持主体描述不变，强化环境光与构图约束后重绘 1 次。
                       - **中度偏差**（服饰细节错乱、配饰缺失）：精简冗余背景修饰词，把服饰与标志道具前移到提示词前 30% 后重绘，最多重试 2 次。
                       - **重度穿帮**（换脸、性别/年龄错乱、多肢体、画风崩坏）：回退检查角色定妆设定描述是否存在矛盾词，修正锚点后再重绘；连续 3 次仍不达标时向用户汇报具体冲突并请求人工裁定。
                    4. **严禁整批无脑重跑**：仅针对质检未通过的单个角色或单个镜头执行定点重绘，保留已达标资产。
                """.trimIndent(),
                enabled = true,
                builtIn = true
            ),
            AgentSkill(
                name = SKILL_CINEMATIC_STORYBOARD_POLISH,
                title = "项目画幅影视级分镜与运镜润色规范",
                description = "规范项目画幅下的电影构图、景别切换节奏、轴线逻辑与图生视频运镜提示词润色标准。",
                body = """
                    # 项目画幅影视级分镜与运镜润色规范

                    编写或润色 `adapt_chapter_storyboard` 产出的分镜脚本时，遵守以下影视工业准则：

                    1. **电影画幅思维**：以项目实际画幅构图安排前景遮挡、中景主体与远景纵深，利用三分法与负空间交代环境关系，杜绝大头贴与静态 PPT 感。
                    2. **景别节奏设计**：
                       - 场景开场以「大远景/全景」建立空间与时间氛围；
                       - 对话与情绪推进交替使用「中景 → 过肩镜头 → 近景/特写」，关键台词或微表情落点给特写；
                       - 动作冲突段缩短单镜时长（2~4 秒）加快剪辑呼吸感，抒情/悬疑段适当拉长（5~8 秒）。
                    3. **180 度轴线与视线匹配**：双人对话镜头严格保持人物左右站位与视线方向一致，切镜不跳轴。
                    4. **可拍可渲染的提示词写法**：
                       - 画面提示词只写「镜头可见的物理元素」（主体动作、光线质感、35mm/50mm 景深、材质细节），禁止出现抽象心理独白或不可视比喻；
                       - 运镜指令单镜聚焦 1 个主运动（如缓慢推镜、跟拍横移、微仰起幅），避免同时叠加多种剧烈运镜导致视频渲染畸变。
                """.trimIndent(),
                enabled = true,
                builtIn = true
            ),
            AgentSkill(
                name = SKILL_EPISODE_QUALITY_GATE,
                title = "成片质检与单镜自愈重绘闭环",
                description = "成片合成前后的完整性巡检、坏文件识别与单镜定点自愈重绘闭环，杜绝因局部缺陷重跑整集。",
                body = """
                    # 成片质检与单镜自愈重绘闭环

                    在执行 `compose_chapter_video` 前后，按以下闭环完成质量把关与低成本自愈：

                    1. **资产完整性预检**：先调用 `get_project_status` 核对目标章节的分镜数量、关键帧图片路径、视频片段路径与配音音轨路径，标出缺失、空路径或零字节坏文件。
                    2. **抽检与异常定位**：对首镜、情绪高潮镜、人物首次出场镜以及时长异常镜头调用 `inspect_visual_consistency` 核查画面穿帮、黑屏、静态冻结或人物漂移。
                    3. **单镜定点自愈（禁止整集重跑）**：
                       - 仅缺关键帧或首帧穿帮：只对故障镜号重跑生图，通过一致性核验后再补渲染该镜视频；
                       - 仅视频渲染失败或运动畸变：保留已达标首帧，收窄运镜幅度后仅重渲染该单镜；
                       - 仅配音缺失或断句异常：使用 `regenerate_shot_media`（shot_id、media_type=voiceover）单独重新生成对应台词音轨，不触碰视频资产。
                    4. **回归验证与放行**：所有故障镜修复完毕后重新执行 `compose_chapter_video`，确认最终成片文件存在、非空且音画完整，再向用户交付结果并如实列出本次自愈修复的镜号。
                """.trimIndent(),
                enabled = true,
                builtIn = true
            ),
            AgentSkill(
                name = SKILL_NOVEL_TO_COMIC_PIPELINE,
                title = "全自动小说转漫画流水线",
                description = "将小说章节改编为竖屏条漫或传统页漫的标准作业流：涵盖画风与角色锁脸、分格编排、并行出图、矢量气泡零费用微调与 PDF/CBZ 导出。",
                body = """
                    # 全自动小说转漫画流水线

                    用户只要分镜时，完成 `adapt_comic_chapter` 就停下，按 `chapter_ids` 顺序汇报所有子话。只画第 3、5 格时，调用 `render_comic_panels` 并传 `panel_indices: [3,5]`。同一格试画多个版本时，指定单格和 `candidate_count`，等用户选定后再用 `edit_comic_structure` 的 `select_candidate`。不得扩大付费范围。
                    拆格、合格、撤销、重做分别用 `split_panel`、`merge_with_next`、`undo`、`redo`。修复对白前从 `get_comic_chapter` 读取当前 `fidelity_issues`，逐条使用 `repair_fidelity` 与 `issue_id`，每次修复后重新读取。仅装订主稿时向 `export_comic_omnibus` 传 `primary_only: true`，省略话次列表。

                    执行小说章节改编漫画（竖屏条漫 Webtoon 或传统页漫）任务时，严格按以下 7 步闭环 SOP 推进，并恪守「纯画面无字生图 + 质检闭环定点自愈 + 矢量气泡与结构零费用微调」铁律：

                    1. **漫画进度盘点与章目读取**：先调用 `list_comic_chapters` 盘点当前工程各漫画话的改编状态、分格数、出图进度与导出产物；需要查看具体分格画面、提示词、气泡坐标或排版详情时，调用 `get_comic_chapter` 读取该话完整结构，并核对故事圣经与角色定妆照（锁脸锚点）是否已就绪。
                    2. **画风锁脸与分格剧本编排**：调用 `adapt_comic_chapter` 将原著章节拆解为连贯的漫画分格剧本，明确全局画风基调、角色外观锁脸锚点、景别构图节奏、画面视觉提示词以及独立的结构化台词/旁白/拟声词气泡数据。**生图画面提示词严禁包含任何文字、拟声词或对话框气泡，所有台词统一交由矢量气泡层渲染。**
                    3. **并行批量出图渲染**：调用 `render_comic_panels` 基于角色锁脸参考与统一画风约束并行生成各分格纯画面底图。
                    4. **视觉质检与单格定点自愈闭环**：`render_comic_panels` 完成后，必须调用 `inspect_comic_quality` 逐格核查画面干净度（无乱码文字或自绘气泡）与角色外观一致性；仅针对质检未通过的故障分格，携带质检返回的 `suggested_prompt_fix` 调用 `regenerate_comic_panel` 执行单格定点重绘，**禁止整话重跑或覆盖已达标分格**。
                    5. **矢量气泡精确零费用微调**：需要修改台词文案、增删对话气泡、修正说话人归属，或精调气泡位置（`normalized_x`/`normalized_y`）与尾巴指向（`tail_toward_x`/`tail_toward_y`）时，必须优先调用 `edit_comic_panel_bubbles` 直接编辑矢量气泡层（0 费用、即时生效），**严禁为了改字、调气泡或修文案而重绘图片**。
                    6. **漫画结构零重绘编辑与章节清理**：需要调整话名或分格结构时，调用 `edit_comic_structure` 执行 `rename_chapter`、`delete_panel`、`reorder_panels` 或 `update_page_layout`，所有结构调整均复用已有底图、无需重绘图片；当用户明确要求移除废弃漫画话时，指定准确的 `chapter_id` 调用 `delete_comic_chapter` 并等待用户审批。改编默认新建版本，禁止擅自覆盖。删除或覆盖仅限已获批准的版本；预算审批后按原参数继续一次，禁止重复付费生产。
                    7. **成稿复核与 PDF/CBZ 导出**：确认全话分格画面、矢量气泡与排版结构无误后，调用 `export_comic_chapter` 合成并导出目标格式的成品漫画（PDF 或 CBZ），核对导出文件存在且非空后再向用户交付。
                    用户要求补格时，使用 `edit_comic_structure` 的 `insert_panel` 创建待绘制分格，再按需单格生图；要求恢复旧图时，先用 `get_comic_chapter` 查询历史图片及编号，再执行 `restore_panel_image`，恢复后重新质检。禁止用重新生图代替历史回退。封面与署名通过 `update_publication` 保存，阅读方向通过 `update_reading_direction`（`LTR`/`RTL`）切换，随后重新导出。多话装订时调用 `export_comic_omnibus`，使用准确且不重复的 `chapter_ids` 按用户指定顺序导出（可选开启 `include_cover_and_toc` 生成封面与目录页）；合集只做本地排版，不额外生图。
                """.trimIndent(),
                enabled = true,
                builtIn = true
            )
        )

        private val BUILT_IN_SKILL_MAP: Map<String, AgentSkill> =
            BUILT_IN_SKILLS.associateBy { it.name }

        fun isValidSkillName(name: String): Boolean = SKILL_NAME_REGEX.matches(name)

        fun defaultBuiltInSkills(): List<AgentSkill> = BUILT_IN_SKILLS
    }
}
