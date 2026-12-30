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
    val updatedAtMs: Long = 0L,
    val tags: List<String> = emptyList(),
    val builtinVersion: Int = 0
)

/**
 * 小说转漫画总脑 Agent 的技能仓库（SKILL.md 文件持久化 + 内置默认技能管理）。
 *
 * 目录结构：`<skillsRootDir>/<skill-name>/SKILL.md`，采用 YAML frontmatter + Markdown 正文格式。
 * 所有读写操作通过对象锁串行化，并通过临时文件 + 原子重命名防止并发写入损坏。
 */
class AgentSkillStore(
    private val skillsRootDir: File
) {
    private val lock = Any()

    @Volatile
    private var initialized = false

    fun ensureInitialized() {
        if (initialized) return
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
     *
     * `tags` 为 null 时保留磁盘上已有标签；传入列表时按去空、去重与长度上限规范化后写入。
     */
    fun saveSkill(
        name: String,
        title: String,
        description: String,
        body: String,
        enabled: Boolean = true,
        tags: List<String>? = null,
        expectedExisting: AgentSkill? = null,
        enforceExpected: Boolean = false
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

            if (enforceExpected) {
                val actual = if (skillFile.exists()) readSkillFileLocked(name, skillFile) else null
                check(actual == expectedExisting) { "技能已变更，请重新确认覆盖" }
            }
            val resolvedTags = tags?.let { sanitizeTags(it) }
                ?: runCatching { readSkillFileLocked(name, skillFile).tags }.getOrDefault(emptyList())
            val resolvedBuiltinVersion = runCatching { readSkillFileLocked(name, skillFile).builtinVersion }.getOrDefault(0)

            val skill = AgentSkill(
                name = name,
                title = normalizedTitle,
                description = normalizedDescription,
                body = normalizedBody,
                enabled = enabled,
                builtIn = name in BUILT_IN_SKILL_MAP,
                updatedAtMs = System.currentTimeMillis(),
                tags = resolvedTags,
                builtinVersion = resolvedBuiltinVersion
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
            ensureBuiltInSkillsInitializedLocked()
            val defaultSkill = BUILT_IN_SKILL_MAP[name]
                ?: throw IllegalArgumentException("「$name」不是内置技能，无法恢复默认")
            val skillFile = resolveSkillFileLocked(name)
                ?: throw IllegalArgumentException("非法的技能路径：$name")

            val restored = defaultSkill.copy(
                builtinVersion = BUILT_IN_SKILL_VERSION,
                updatedAtMs = System.currentTimeMillis()
            )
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
        if (initialized) return
        DEPRECATED_CINEMA_SKILLS.forEach { legacyName ->
            val legacyDir = File(skillsRootDir, legacyName)
            if (legacyDir.exists()) runCatching { legacyDir.deleteRecursively() }
        }
        if (!skillsRootDir.exists()) {
            skillsRootDir.mkdirs()
        }
        for (builtIn in defaultBuiltInSkills()) {
            val skillFile = resolveSkillFileLocked(builtIn.name) ?: continue
            if (!skillFile.isFile) {
                writeSkillFileAtomicallyLocked(
                    skillFile,
                    builtIn.copy(builtinVersion = BUILT_IN_SKILL_VERSION, updatedAtMs = System.currentTimeMillis())
                )
                continue
            }
            val existing = runCatching { readSkillFileLocked(builtIn.name, skillFile) }.getOrNull() ?: continue
            if (existing.builtinVersion >= BUILT_IN_SKILL_VERSION) continue
            if (!isUnmodifiedLegacyBuiltIn(existing)) continue
            // Upgrade untouched legacy built-ins in place while preserving the user's enabled/disabled choice.
            val upgraded = builtIn.copy(
                enabled = existing.enabled,
                builtinVersion = BUILT_IN_SKILL_VERSION,
                updatedAtMs = System.currentTimeMillis()
            )
            writeSkillFileAtomicallyLocked(skillFile, upgraded)
        }
        initialized = true
    }

    private fun isUnmodifiedLegacyBuiltIn(existing: AgentSkill): Boolean {
        if (!existing.builtIn || existing.name !in BUILT_IN_SKILL_MAP) return false
        if (existing.title == BUILT_IN_SKILL_MAP[existing.name]?.title &&
            existing.description == BUILT_IN_SKILL_MAP[existing.name]?.description &&
            existing.body.trim() == BUILT_IN_SKILL_MAP[existing.name]?.body?.trim()) {
            return true
        }
        val legacy = LEGACY_V1_BUILTIN_SKILLS[existing.name] ?: return false
        return existing.title == legacy.title &&
            existing.description == legacy.description &&
            existing.body.trim() == legacy.body.trim()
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
        if (skill.builtIn || skill.builtinVersion > 0) {
            append("builtin_version: ").append(skill.builtinVersion).append('\n')
        }
        if (skill.tags.isNotEmpty()) {
            append("tags: ").append(encodeYamlTagList(skill.tags)).append('\n')
        }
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
        var parsedBuiltinVersion = 0
        var parsedTags: List<String> = emptyList()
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
                        "builtin_version" -> {
                            parsedBuiltinVersion = decodeYamlScalar(rawVal).trim().toIntOrNull() ?: 0
                        }
                        "tags" -> {
                            parsedTags = parseYamlTagList(rawVal)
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
            updatedAtMs = 0L,
            tags = parsedTags,
            builtinVersion = if (fallbackName in BUILT_IN_SKILL_MAP) parsedBuiltinVersion else 0
        )
    }

    private fun sanitizeTags(tags: List<String>): List<String> =
        tags.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { it.take(MAX_TAG_LENGTH) }
            .distinct()
            .take(MAX_TAGS)
            .toList()

    private fun encodeYamlTagList(tags: List<String>): String =
        tags.joinToString(separator = ", ", prefix = "[", postfix = "]") { encodeYamlScalar(it) }

    private fun parseYamlTagList(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val inner = if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        return splitYamlListItems(inner)
            .mapNotNull { item -> decodeYamlScalar(item.trim()).trim().takeIf { it.isNotEmpty() } }
            .take(MAX_TAGS)
    }

    private fun splitYamlListItems(inner: String): List<String> {
        val items = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var index = 0
        while (index < inner.length) {
            val ch = inner[index]
            when {
                quote != null -> {
                    current.append(ch)
                    if (ch == '\\' && quote == '"' && index + 1 < inner.length) {
                        current.append(inner[index + 1])
                        index += 1
                    } else if (ch == quote) {
                        quote = null
                    }
                }
                ch == '"' || ch == '\'' -> {
                    quote = ch
                    current.append(ch)
                }
                ch == ',' -> {
                    items += current.toString()
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            index += 1
        }
        if (current.isNotEmpty()) items += current.toString()
        return items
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
        private const val FRONTMATTER_DELIMITER = "---"
        private const val TRUNCATION_NOTICE = "\n...（技能目录已截断）"
        private const val MAX_TAGS = 16
        private const val MAX_TAG_LENGTH = 32
        const val SKILL_FILE_NAME = "SKILL.md"
        const val DEFAULT_CATALOG_MAX_CHARS = 3200

        const val SKILL_NOVEL_TO_COMIC_PIPELINE = "novel-to-comic-pipeline"
        const val SKILL_CHARACTER_CONSISTENCY_AUDIT = "character-consistency-audit"
        const val SKILL_DUAL_MODEL_ROUTING = "dual-model-routing-inpaint"
        const val SKILL_CLOUD_SAFETY_TRANSLATION = "cloud-safety-translation"

        const val BUILT_IN_SKILL_VERSION = 2

        private val DEPRECATED_CINEMA_SKILLS = setOf(
            "novel-to-cinema-pipeline",
            "cinematic-storyboard-polish",
            "episode-quality-gate"
        )

        private val SKILL_NAME_REGEX = Regex("^[a-z0-9_-]{2,64}$")

        private val BUILT_IN_SKILL_ORDER = listOf(
            SKILL_NOVEL_TO_COMIC_PIPELINE,
            SKILL_CHARACTER_CONSISTENCY_AUDIT,
            SKILL_DUAL_MODEL_ROUTING,
            SKILL_CLOUD_SAFETY_TRANSLATION
        )

        private val BUILT_IN_SKILLS: List<AgentSkill> = listOf(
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
                    4. **视觉质检与单格定点自愈闭环**：`render_comic_panels` 完成后，必须调用 `inspect_comic_quality` 逐格核查画面干净度（无乱码文字或自绘气泡）与角色外观一致性；仅针对质检未通过的故障分格，携带质检返回的 `suggested_prompt_fix` 调用 `regenerate_comic_panel` 执行单格定点重绘（若仅修脸、修眼神、修手或衣领等局部瑕疵且构图已达标，优先使用局部重绘工具 `inpaint_comic_panel`），**禁止整话重跑或覆盖已达标分格**。
                    5. **矢量气泡精确零费用微调**：需要修改台词文案、增删对话气泡、修正说话人归属，或精调气泡位置（`normalized_x`/`normalized_y`）与尾巴指向（`tail_toward_x`/`tail_toward_y`）时，必须优先调用 `edit_comic_panel_bubbles` 直接编辑矢量气泡层（0 费用、即时生效），**严禁为了改字、调气泡或修文案而重绘图片**。
                    6. **漫画结构零重绘编辑与章节清理**：需要调整话名或分格结构时，调用 `edit_comic_structure` 执行 `rename_chapter`、`delete_panel`、`reorder_panels` 或 `update_page_layout`，所有结构调整均复用已有底图、无需重绘图片；当用户明确要求移除废弃漫画话时，指定准确的 `chapter_id` 调用 `delete_comic_chapter` 并等待用户审批。改编默认新建版本，禁止擅自覆盖。删除或覆盖仅限已获批准的版本；费用仅统计，禁止重复付费生产。
                    7. **成稿复核与 PDF/CBZ 导出**：确认全话分格画面、矢量气泡与排版结构无误后，调用 `export_comic_chapter`。按要求设置 `export_strips`（拼接长图）、`export_pages`（单页图）、`export_pdf`、`export_cbz`，核对导出文件存在且非空后再向用户交付。指定主稿时，先核对目标版本的 `chapter_id`，再调用 `edit_comic_structure` 的 `set_primary_edition`，保留其他版本。
                    用户要求补格时，使用 `edit_comic_structure` 的 `insert_panel` 创建待绘制分格，再按需单格生图；要求恢复旧图时，先用 `get_comic_chapter` 查询历史图片及编号，再执行 `restore_panel_image`，恢复后重新质检。禁止用重新生图代替历史回退。封面与署名通过 `update_publication` 保存，阅读方向通过 `update_reading_direction`（`LTR`/`RTL`）切换，随后重新导出。多话装订时调用 `export_comic_omnibus`，使用准确且不重复的 `chapter_ids` 按用户指定顺序导出（可选开启 `include_cover_and_toc` 生成封面与目录页）；合集只做本地排版，不额外生图。
                """.trimIndent(),
                enabled = true,
                builtIn = true
            ),
            AgentSkill(
                name = SKILL_CHARACTER_CONSISTENCY_AUDIT,
                title = "角色与场景视觉一致性核验",
                description = "漫画角色与场景视觉一致性核验规范，防止多格/跨话换脸、换装与画风漂移",
                body = """
# 漫画角色与场景视觉一致性核验规范

1. 先通过 `generate_character_portraits` 生成并锁定主角设定图与核心场景参考图。
2. 绘制分格后调用 `inspect_comic_quality` 或 `inspect_visual_consistency`，重点核查：
   - 角色发型、发色、脸型、服饰与配饰是否与视觉圣经一致；
   - 画风、线稿粗细与色调是否在整话内保持统一；
   - 是否存在多指、五官错位、乱码文字或水印。
3. 发现不合格分格时，调用 `regenerate_comic_panel` 补充针对性修正提示词重绘；若仅需修复脸部、眼神、手指或衣领等局部瑕疵且整体构图已达标，优先使用 `inpaint_comic_panel` 做局部重绘。
                """.trimIndent(),
                enabled = true,
                builtIn = true,
                builtinVersion = BUILT_IN_SKILL_VERSION
            ),
            AgentSkill(
                name = SKILL_DUAL_MODEL_ROUTING,
                title = "顶通双模型混排路由与局部重绘",
                description = "按镜头重要度混排 gpt-image-2.6-sunburst 与 agnes-image-2.5-flash：批量 model_override 分配、参考图上限与跨模型色调统一、复合分镜、慢动作扩镜与 inpaint_comic_panel 局部修脸修手。",
                body = """
# 顶通双模型混排路由与局部重绘

1. **双模型分工原则**：
   - `gpt-image-2.6-sunburst`（高精度重点模型）：分配给高潮冲突、面部特写、双人压迫/亲密互动、眼神微表情、跨屏出血大格（`FULL_BLEED_HERO`）与重要卡点格。它自带 `sunburst` 信号量限流，适合少量高价值分格。
   - `agnes-image-2.5-flash`（轻量快速模型）：分配给过场衔接、呼吸留白、环境远景、普通对话与走位格，降低成本与耗时。
   - **参考图上限**：`agnes-image` / `flash` 系列身份分离能力较弱，系统会自动把参考图收敛至最多 **4 张**，请勿为了绕过上限塞入无关参考；出现人物混淆时应改用 `sunburst` 或先减少无关出场角色。
2. **用 `model_override` 设置单格/批量模型**：
   - 单格设置：调用 `edit_comic_structure`，`action="update_panel_director"`，传 `chapter_id` + `panel_id`（或 1-based `panel_index`）+ `model_override: "gpt-image-2.6-sunburst"`（或 `"agnes-image-2.5-flash"`）。
   - 批量设置：同一 `action="update_panel_director"` 传非空 `panel_indexes`（1-based 整数数组，如 `[1,4,5,9]`）或 `panel_ids`（字符串数组）+ `model_override`，批量非空时优先于 `panel_id`/`panel_index`。返回 `updated_panel_ids` 与 `updated_count`。参数非法会整批拒绝且不部分写入。
   - 传 `model_override: ""`（空串）可清除单格覆盖、恢复跟随全局默认绘图模型。
   - **网关与 Key 自动匹配**：单格 `model_override` 会自动在绘图模型库（IMAGE 槽位档案）中查找同 `modelName`（或档案 ID/名称）的档案，命中则使用该档案完整的网关 `baseUrl`、API Key、画质参数与参考图上限，避免跨中转网关 401/404；未命中档案时才回退为在当前生图配置中替换 `modelName`（并自动剥离 `gpt-image` 专属参数）。请确保绘图模型库中已分别配好两个模型的档案。
3. **跨模型混排色调统一**：混用 `sunburst` 与 `flash` 时若出现肤色冷暖/明暗割裂，调用 `edit_comic_structure` 的独立 action `update_project_render_policy` 传 `harmonize_same_scene_tone: true`（不要塞进 `update_panel_director`）。章节柔光 Bloom 用 `update_project_render_policy` 的 `warm_glow_strength`（0.0–0.6）设置。
4. **复合分镜与慢动作扩镜**：
   - 复合分镜用 `update_panel_director` 的 `composite_layout`（`INSET_BOTTOM_RIGHT` / `INSET_BOTTOM_LEFT` / `SPLIT_VERTICAL_LR` / `DIAGONAL_SPLIT_LR`）+ `inset_focus_prompt` 指定副格焦点（如指尖、咬唇、眼神），重点对峙格配 `sunburst`；`action_beat`（`ANTICIPATION`→`CONTACT`→`PEAK`→`AFTERGLOW`）与 `gutter_transition`（`BREATHING_WHITE` / `FADE_TO_DARK` 等）可一起批量编排慢动作组镜节奏。
   - 若当前会话工具列表中提供了慢动作扩镜/AI 拆镜类工具，可先扩出连续微镜头组，再用批量 `update_panel_director` 为峰值拍子分配 `sunburst`、其余过渡拍子分配 `agnes-image-2.5-flash`；不要臆造不存在的工具名。
5. **局部重绘 `inpaint_comic_panel`（付费工具）使用场景**：
   - 适用：整格构图、光影、姿势和背景都已满意，仅脸部崩坏/眼神涣散（`repair_preset: "FACE_EYES"` 或 `"EYES_ONLY"`）、手指粘连（`"HANDS"`）、领口锁骨穿模（`"COLLAR_CLAVICLE"`）、衣褶瑕疵（`"DRAPERY_FOLDS"`）、绯红微汗不足（`"BLUSH_SWEAT"`）或局部自定义小修改（传 `instruction` 优先于预设指令）。
   - 前提与效果：目标分格必须已有可读底图（`hasReadableImage`）；默认 `use_auto_mask: true` 会自动检测人脸并按 `repair_preset` 渲染语义蒙版（蒙版失败会回退整图参考局部重绘并在 `mask_source`/`mask_note` 说明）。成功后新图直接替换当前 `imagePath`、递增 `revision`，旧图保留在 `historyImagePaths`（可用 `restore_panel_image` 回退），**不会写入 `candidates`**；若需候选对比请改用 `render_comic_panels` 的 `candidate_count`。
   - 不适合：需要大改构图、换姿势、换景别或整格换画风——这些情况应改用 `regenerate_comic_panel`（整格重绘，可用 `prompt_override`）。局部重绘后若提示需要视觉质检，调用 `inspect_comic_quality` 补检，不要重复提交同一付费请求。
                """.trimIndent(),
                enabled = true,
                builtIn = true,
                builtinVersion = BUILT_IN_SKILL_VERSION
            ),
            AgentSkill(
                name = SKILL_CLOUD_SAFETY_TRANSLATION,
                title = "云端安全视觉转译与防拒画",
                description = "配置 WebtoonCloudSafetyTier 三档安全视觉转译（暧昧拉扯/顶通含蓄借位/剪影水雾），用 update_project_render_policy 独立设置项目安全档位，并用借位、光影与局部特写改写规避 imageRefusal 风控拒画。",
                body = """
# 云端安全视觉转译与防拒画

1. **`WebtoonCloudSafetyTier` 三档区别**（作用于自然语言云端模型如 `gpt-image` / `agnes-image` 的安全视觉转译）：
   - `ROMANTIC_TENSION`（暧昧拉扯）：最克制，侧重距离压迫、视线锁死、指尖轻触、领口微松与微红呼吸感；适合感情试探、推拉暧昧阶段，过审最稳但裸露与肢体尺度最小。
   - `CLASSIC_IMPLIED`（顶通含蓄借位，日常高张力首选）：电影感含蓄借位——前景虚化肩背、垂落发丝、被单/衣褶遮挡、局部反应特写（湿润瞳孔、轻咬唇瓣、紧攥床单的指节、锁骨微汗），兼顾顶通韩漫美感与商业云端稳定过审。
   - `SILHOUETTE_MIST`（高张力剪影水雾，最高敏感受阻时使用）：亲密峰值改用暗室强逆光剪影、百叶窗光条、浴室水雾/柔焦光晕、床帷遮挡与凌乱衣料局部构图呈现氛围，重点刻画情绪表情与光影反差，绝不直白出现敏感裸露细节。
2. **必须用独立 action 设置项目级安全档位**：
   - 调用 `edit_comic_structure`，`action="update_project_render_policy"`，传 `cloud_safety_tier: "ROMANTIC_TENSION" | "CLASSIC_IMPLIED" | "SILHOUETTE_MIST"`（传 `"NONE"` 或空串清除档位）。
   - **切勿**把 `cloud_safety_tier` / `harmonize_same_scene_tone` / `warm_glow_strength` 传给 `update_panel_director`——它只改分格导演字段，会忽略并在 summary 提示全局参数未修改。
   - 项目级安全档位会影响后续 `adapt_comic_chapter` 剧本转译与生图提示词安全改写；**已生成的分格底图或已写好的旧 `visual_prompt` 不会自动重算**，调整档位后需对目标分格重新出图或重绘才会生效。
3. **提示词安全视觉转译写作规范（预防拒画）**：
   - 画面提示词（`visual_prompt` 与 `inpaint_comic_panel` 的 `instruction`）严禁出现直露性器官名称、直露性动作动词、强迫/露骨体液词或英文 `nude/naked/explicit/NSFW` 等敏感触发词。
   - 用以下替代语言保留张力：暧昧张力（“呼吸交错、鼻尖咫尺、指尖扣紧手腕、强势对视压迫”）、光影剪影（“暗室逆光轮廓、百叶窗切光、蒸汽水雾柔焦”）、遮挡借位（“前景虚化肩背遮挡、被单与垂坠衣褶遮掩、门外偷窥视角只拍局部”）与无脸局部特写（配合 `detail_insert_focus`：`HANDS_WRIST_GRIP` 扣腕指尖 / `NECK_COLLARBONE` 颈侧锁骨 / `WAIST_FABRIC_DRAPE` 腰线衣料 / `SHOES_FLOOR_PROPS` 散落高跟鞋与凌乱床单，并配 `micro_expression` 如 `BITING_LIP_TENSE`、`WATERY_UNFOCUSED`）。
   - 生图提示词只写纯视觉画面，不要写入对白文字（对白走 `edit_comic_panel_bubbles` 矢量气泡层）。
4. **遇到 `imageRefusal` / 风控拒画时的处置流程**：
   - 识别信号：工具返回 `ok=false`、`status=FAILED`、`failure_reason`/`error` 含内容审核/安全策略/敏感内容/NSFW/policy violation/moderation blocked/content filter/拒画等字样，或 `ComicRegionEditReport` / 质检报告提示安全策略拦截。此类失败不会覆盖原有可读底图（`commitPanel` 保留旧图）。
   - 第一步（改写提示词重试）：先用 `get_comic_chapter` 查看该格 `visual_prompt`，找出直露词并改写为借位/剪影/局部特写表达，然后调用 `regenerate_comic_panel` 传 `prompt_override`（整格重绘）或 `inpaint_comic_panel` 传安全改写的 `instruction`（局部修改）重试。
   - 第二步（降级安全档位）：若改写后仍被风控拦截，用 `edit_comic_structure` 的 `action="update_project_render_policy"` 按 `ROMANTIC_TENSION` → `CLASSIC_IMPLIED` → `SILHOUETTE_MIST` 方向收紧（更保守）安全档位（若当前已是 `CLASSIC_IMPLIED` 则降至 `SILHOUETTE_MIST`），再重试失败分格。
   - 纪律：禁止对同一被拒分格原封不动反复重试烧钱（单轮相同付费请求会被系统拦截，连续失败会触发熔断）；两次改写+降档仍被拒时，保留旧图或跳过该格并向用户如实汇报，请用户确认尺度方向。
                """.trimIndent(),
                enabled = true,
                builtIn = true,
                builtinVersion = BUILT_IN_SKILL_VERSION
            )
        )

        private val BUILT_IN_SKILL_MAP: Map<String, AgentSkill> =
            BUILT_IN_SKILLS.associateBy { it.name }

        // Exact v1 snapshots of legacy built-ins so untouched legacy files can be upgraded safely.
        // Only titles/descriptions/bodies identical to a known default (or explicitly stamped with
        // builtin_version >= BUILT_IN_SKILL_VERSION) are auto-upgraded; user edits are never overwritten.
        private val LEGACY_V1_BUILTIN_SKILLS: Map<String, AgentSkill> = mapOf(
            SKILL_NOVEL_TO_COMIC_PIPELINE to AgentSkill(
                name = SKILL_NOVEL_TO_COMIC_PIPELINE,
                title = "全自动小说转漫画流水线",
                description = "将小说章节改编为竖屏条漫或传统页漫的标准作业流：涵盖画风与角色锁脸、分格编排、并行出图、矢量气泡零费用微调与 PDF/CBZ 导出。",
                body = BUILT_IN_SKILLS.first { it.name == SKILL_NOVEL_TO_COMIC_PIPELINE }.body.replace(
                    "（若仅修脸、修眼神、修手或衣领等局部瑕疵且构图已达标，优先使用局部重绘工具 `inpaint_comic_panel`）",
                    ""
                ),
                enabled = true,
                builtIn = true
            ),
            SKILL_CHARACTER_CONSISTENCY_AUDIT to AgentSkill(
                name = SKILL_CHARACTER_CONSISTENCY_AUDIT,
                title = "角色与场景视觉一致性核验",
                description = "漫画角色与场景视觉一致性核验规范，防止多格/跨话换脸、换装与画风漂移",
                body = BUILT_IN_SKILLS.first { it.name == SKILL_CHARACTER_CONSISTENCY_AUDIT }.body
                    .substringBefore("\n3. 发现不合格分格时，调用 `regenerate_comic_panel` 补充针对性修正提示词重绘；若仅需修复脸部") +
                    "\n3. 发现不合格分格时，调用 `regenerate_comic_panel` 补充针对性修正提示词重绘。",
                enabled = true,
                builtIn = true
            )
        )

        fun isValidSkillName(name: String): Boolean = SKILL_NAME_REGEX.matches(name)

        fun defaultBuiltInSkills(): List<AgentSkill> =
            BUILT_IN_SKILLS.map { it.copy(builtinVersion = BUILT_IN_SKILL_VERSION) }
    }
}
