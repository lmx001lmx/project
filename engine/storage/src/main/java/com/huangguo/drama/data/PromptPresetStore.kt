package com.huangguo.drama.data

import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
enum class PresetCategory(val label: String) {
    CINEMA_LIGHTING("光影布光"),
    CAMERA_GRAMMAR("画面构图"),
    GENRE_MOOD("题材氛围"),
    CUSTOM("自定义预设")
}

@Serializable
data class PromptPreset(
    val id: String,
    val name: String,
    val category: PresetCategory,
    val lensSpec: String,
    val lightingSpec: String,
    val colorGradeSpec: String,
    val promptSuffix: String,
    val isBuiltIn: Boolean = false,
    val customCategoryLabel: String = ""
) {
    val categoryLabel: String
        get() = if (category == PresetCategory.CUSTOM) customCategoryLabel.trim().ifBlank { category.label } else category.label

    val compositionSpec: String
        get() = if (category == PresetCategory.CUSTOM && lensSpec.trim() == "自定义" &&
            lightingSpec.isBlank() && colorGradeSpec.isBlank() && customCategoryLabel.isBlank()
        ) "" else lensSpec
}

private fun PromptPreset.normalizedCustom(id: String) = copy(
    id = id,
    name = name.trim(),
    lensSpec = compositionSpec.trim(),
    lightingSpec = lightingSpec.trim(),
    colorGradeSpec = colorGradeSpec.trim(),
    promptSuffix = promptSuffix.trim(),
    customCategoryLabel = customCategoryLabel.trim(),
    isBuiltIn = false
)

class PromptPresetStore(private val baseDir: File) {

    private val storageFile: File = File(baseDir, PRESETS_FILE_NAME)

    /**
     * 列出全部预设（内置预设在前，自定义预设在后）。
     */
    fun listAllPresets(): List<PromptPreset> = synchronized(lock) {
        BUILT_IN_PRESETS + readCustomPresetsLocked()
    }

    /**
     * 仅列出用户自定义预设。
     */
    fun listCustomPresets(): List<PromptPreset> = synchronized(lock) {
        readCustomPresetsLocked()
    }

    /**
     * 按分类筛选预设。
     */
    fun listPresetsByCategory(category: PresetCategory): List<PromptPreset> =
        listAllPresets().filter { it.category == category }

    /**
     * 按 ID 查找预设（支持内置与自定义）。
     */
    fun getPresetById(presetId: String): PromptPreset? {
        val targetId = presetId.trim()
        if (targetId.isEmpty()) return null
        return listAllPresets().firstOrNull { it.id == targetId }
    }

    /**
     * 新增或更新自定义预设。
     * 若 ID 为空则自动生成；禁止覆盖内置预设 ID，且强制标记 `isBuiltIn = false`。
     */
    fun saveCustomPreset(preset: PromptPreset): PromptPreset {
        require(preset.name.isNotBlank()) { "预设名称不能为空" }
        val candidateId = preset.id.trim().ifEmpty { "custom_${UUID.randomUUID()}" }
        require(candidateId !in BUILT_IN_PRESET_IDS) {
            "不能覆盖内置画面预设 $candidateId"
        }
        val normalized = preset.normalizedCustom(candidateId)

        return synchronized(lock) {
            val existing = readCustomPresetsLocked(failOnError = true).toMutableList()
            val index = existing.indexOfFirst { it.id == normalized.id }
            if (index >= 0) {
                existing[index] = normalized
            } else {
                existing += normalized
            }
            writeCustomPresetsAtomicallyLocked(existing)
            normalized
        }
    }

    /**
     * 删除指定 ID 的自定义预设。内置预设受保护不可删除，直接返回 false。
     */
    fun deleteCustomPreset(presetId: String): Boolean {
        val targetId = presetId.trim()
        if (targetId.isEmpty() || targetId in BUILT_IN_PRESET_IDS) {
            return false
        }
        return synchronized(lock) {
            val existing = readCustomPresetsLocked(failOnError = true)
            val updated = existing.filterNot { it.id == targetId }
            if (updated.size == existing.size) {
                return@synchronized false
            }
            writeCustomPresetsAtomicallyLocked(updated)
            true
        }
    }

    /**
     * 从数据库分镜实体 [StoryboardShotEntity] 提取构图、光影与配色要素，生成并保存为自定义预设。
     */
    fun createPresetFromShot(
        name: String,
        shot: StoryboardShotEntity,
        category: PresetCategory = PresetCategory.CUSTOM
    ): PromptPreset {
        val scale = ShotScale.entries.firstOrNull {
            it.name.equals(shot.scaleName.trim(), ignoreCase = true)
        } ?: ShotScale.MS

        return buildAndSavePresetFromParts(
            name = name,
            category = category,
            visualPrompt = shot.visualPrompt,
            emotionMood = shot.emotionMood,
            scale = scale
        )
    }

    /**
     * 从领域模型 [StoryboardShot] 提取构图、光影与配色要素，生成并保存为自定义预设。
     */
    fun createPresetFromShot(
        name: String,
        shot: StoryboardShot,
        category: PresetCategory = PresetCategory.CUSTOM
    ): PromptPreset = buildAndSavePresetFromParts(
        name = name,
        category = category,
        visualPrompt = shot.visualPrompt,
        emotionMood = shot.emotionMood,
        scale = shot.scale
    )

    /**
     * 将预设的构图、光影、配色与风格后缀去重拼装到 [basePrompt]。
     */
    fun applyPresetToPrompt(basePrompt: String, preset: PromptPreset): String {
        val trimmedBase = basePrompt.trim()
        val baseLower = trimmedBase.lowercase()
        val seenClauses = HashSet<String>()

        if (trimmedBase.isNotEmpty()) {
            splitPromptClauses(trimmedBase).forEach { clause ->
                seenClauses.add(clause.lowercase())
            }
        }

        val presetFragments = listOf(
            preset.compositionSpec,
            preset.lightingSpec,
            preset.colorGradeSpec,
            preset.promptSuffix
        )

        val toAppend = mutableListOf<String>()
        for (fragment in presetFragments) {
            for (clause in splitPromptClauses(fragment)) {
                val lower = clause.lowercase()
                if (lower.isEmpty()) continue
                if (seenClauses.contains(lower) || baseLower.contains(lower)) continue
                seenClauses.add(lower)
                toAppend += clause
            }
        }

        if (toAppend.isEmpty()) {
            return trimmedBase
        }
        val suffix = toAppend.joinToString("，")
        if (trimmedBase.isEmpty()) {
            return suffix
        }
        val cleanedBase = trimmedBase.trimEnd('，', ',', '。', ';', '；')
        return "$cleanedBase，$suffix"
    }

    fun applyPresetToShot(
        shot: StoryboardShotEntity,
        preset: PromptPreset,
        isLocked: Boolean = false
    ): StoryboardShotEntity {
        if (isLocked) return shot
        val updatedPrompt = applyPresetToPrompt(shot.visualPrompt, preset)
        if (updatedPrompt == shot.visualPrompt) return shot
        return shot.copy(
            visualPrompt = updatedPrompt,
            updatedAt = System.currentTimeMillis()
        )
    }

    fun applyPresetToShot(
        shot: StoryboardShot,
        preset: PromptPreset,
        isLocked: Boolean = false
    ): StoryboardShot {
        if (isLocked) return shot
        val updatedPrompt = applyPresetToPrompt(shot.visualPrompt, preset)
        if (updatedPrompt == shot.visualPrompt) return shot
        return shot.copy(
            visualPrompt = updatedPrompt,
            updatedAt = System.currentTimeMillis()
        )
    }

    /**
     * 导出全部用户自定义预设为 JSON 字符串（不包含内置预设）。
     */
    fun exportCustomPresetsJson(): String = synchronized(lock) {
        encodePresetsJson(readCustomPresetsLocked())
    }

    /**
     * 从 JSON 字符串导入并合并自定义预设（按 ID 去重、跳过内置 ID 冲突与无效项），返回实际新增条数。
     */
    fun importCustomPresetsJson(json: String): Int {
        val parsed = parsePresetsJson(json)
        if (parsed.isEmpty()) return 0

        return synchronized(lock) {
            val existing = readCustomPresetsLocked(failOnError = true)
            val seenIds = existing.map { it.id }.toMutableSet()
            val toAdd = mutableListOf<PromptPreset>()

            for (candidate in parsed) {
                if (candidate.name.isBlank()) continue
                val candidateId = candidate.id.trim().ifEmpty { "custom_${UUID.randomUUID()}" }
                if (candidateId in BUILT_IN_PRESET_IDS) continue
                if (!seenIds.add(candidateId)) continue
                toAdd += candidate.normalizedCustom(candidateId)
            }

            if (toAdd.isEmpty()) return@synchronized 0
            writeCustomPresetsAtomicallyLocked(existing + toAdd)
            toAdd.size
        }
    }

    private fun buildAndSavePresetFromParts(
        name: String,
        category: PresetCategory,
        visualPrompt: String,
        emotionMood: String,
        scale: ShotScale,
    ): PromptPreset {
        val clauses = splitPromptClauses(visualPrompt)
        val lensClauses = mutableListOf<String>()
        val lightingClauses = mutableListOf<String>()
        val colorClauses = mutableListOf<String>()
        val extraClauses = mutableListOf<String>()

        for (clause in clauses) {
            val lower = clause.lowercase()
            when {
                LENS_KEYWORDS.any { lower.contains(it) } -> lensClauses += clause
                LIGHTING_KEYWORDS.any { lower.contains(it) } -> lightingClauses += clause
                COLOR_KEYWORDS.any { lower.contains(it) } -> colorClauses += clause
                else -> extraClauses += clause
            }
        }

        val lensSpec = lensClauses.joinToString("，").ifBlank {
            "${scale.label}构图，主体轮廓清晰"
        }
        val lightingSpec = lightingClauses.joinToString("，").ifBlank {
            "明暗层次自然"
        }
        val colorGradeSpec = colorClauses.joinToString("，").ifBlank {
            val mood = emotionMood.trim()
            if (mood.isNotEmpty()) "用色调表现${mood}的氛围" else "保持原有配色或灰阶"
        }
        val promptSuffix = extraClauses.joinToString("，").ifBlank {
            visualPrompt.trim().ifBlank { "${scale.label}" }
        }

        val draft = PromptPreset(
            id = "custom_${UUID.randomUUID()}",
            name = name,
            category = category,
            lensSpec = lensSpec,
            lightingSpec = lightingSpec,
            colorGradeSpec = colorGradeSpec,
            promptSuffix = promptSuffix,
            isBuiltIn = false
        )
        return saveCustomPreset(draft)
    }

    private fun readCustomPresetsLocked(failOnError: Boolean = false): List<PromptPreset> {
        if (!storageFile.exists() || !storageFile.isFile) return emptyList()
        val raw = try {
            storageFile.readText(Charsets.UTF_8)
        } catch (io: java.io.IOException) {
            if (failOnError) throw io
            return emptyList()
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        return try {
            presetJson.decodeFromString(presetListSerializer, trimmed)
                .filter { it.id.isNotBlank() && it.id !in BUILT_IN_PRESET_IDS && it.name.isNotBlank() }
                .map { it.copy(isBuiltIn = false) }
        } catch (err: IllegalArgumentException) {
            quarantineCorruptPresetsLocked()
            if (failOnError) {
                throw IllegalStateException("提示词预设文件已损坏，已备份原文件并中止覆盖写入", err)
            }
            emptyList()
        }
    }

    private fun quarantineCorruptPresetsLocked() {
        runCatching {
            if (storageFile.exists() && storageFile.isFile && storageFile.length() > 0L) {
                val backup = File(baseDir, "${storageFile.name}.corrupt.${System.currentTimeMillis()}")
                storageFile.copyTo(backup, overwrite = false)
            }
        }
    }

    private fun writeCustomPresetsAtomicallyLocked(presets: List<PromptPreset>) {
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
        val tmpFile = File(baseDir, "${storageFile.name}.tmp")
        val encodedBytes = encodePresetsJson(presets).toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encodedBytes)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                    // 某些虚拟文件系统不支持 fsync，忽略即可
                }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (e: Exception) {
            try {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            } catch (_: Exception) {
                // ignore cleanup failure
            }
            throw e
        }
    }

    companion object {
        // Separate workbench instances can edit the same presets file from IO threads.
        private val lock = Any()
        const val PRESETS_FILE_NAME = "prompt_presets.json"

        private val CLAUSE_SPLIT_REGEX = Regex("[,，。;；\n]+")

        private val LENS_KEYWORDS = listOf(
            "mm", "定焦", "广角", "长焦", "特写", "景深", "机位", "构图", "留白", "前景",
            "镜头", "焦段", "荷兰角", "变形", "手摇", "跟拍", "arri", "lens", "focal"
        )
        private val LIGHTING_KEYWORDS = listOf(
            "光", "影", "逆光", "侧光", "顶光", "柔光", "明暗", "曝光",
            "过曝", "伦勃朗", "丁达尔", "霓虹", "light", "shadow", "backlight", "chiaroscuro"
        )
        private val COLOR_KEYWORDS = listOf(
            "色", "调", "暖金", "冷月", "青橙", "饱和", "对比", "反差", "网点", "灰阶", "浓墨", "淡墨",
            "胶片", "复古", "滤镜", "暮色", "grade", "tone", "palette", "film"
        )

        private val presetJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            encodeDefaults = true
            prettyPrint = true
        }

        private val presetListSerializer = ListSerializer(PromptPreset.serializer())

        val BUILT_IN_PRESETS: List<PromptPreset> = listOf(
            PromptPreset(
                id = "builtin_comic_screentone",
                name = "黑白线稿与网点",
                category = PresetCategory.CAMERA_GRAMMAR,
                lensSpec = "用前景轮廓框住主体，视线方向留白",
                lightingSpec = "背光面用整块黑影概括，受光边缘留白",
                colorGradeSpec = "黑白灰三阶，疏密网点区分远近",
                promptSuffix = "外轮廓粗线收笔，细线刻画表情和衣褶",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_comic_ink",
                name = "水墨留白",
                category = PresetCategory.GENRE_MOOD,
                lensSpec = "主体偏置，背景大幅留白",
                lightingSpec = "以纸白表现亮部，淡墨铺出暗面",
                colorGradeSpec = "近景浓墨，远景淡墨渐隐",
                promptSuffix = "干笔勾勒主体，湿笔晕染背景，保留纸纹",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_comic_cel",
                name = "彩漫冷暖光影",
                category = PresetCategory.CINEMA_LIGHTING,
                lensSpec = "主体轮廓清晰，背景简化为分层色块",
                lightingSpec = "暖色侧光照亮主体，投影边缘利落",
                colorGradeSpec = "冷蓝暗部衬托暖橙亮部，背景降低饱和度",
                promptSuffix = "清晰墨线搭配平涂色块，高光集中在视觉焦点",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_cold_moon_ancient_backlight",
                name = "冷月古装逆光",
                category = PresetCategory.CINEMA_LIGHTING,
                lensSpec = "ARRI Alexa 50mm f/1.4定焦浅景深",
                lightingSpec = "清冷月光轮廓逆光，轻薄夜雾丁达尔光束，暗部层次克制",
                colorGradeSpec = "青灰冷月调，低饱和墨蓝阴影，微银高光",
                promptSuffix = "真人实拍古装电影质感，月夜逆光勾勒发丝与衣袂轮廓，自然胶片颗粒",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_rainy_neon_cyber",
                name = "雨夜霓虹赛博",
                category = PresetCategory.GENRE_MOOD,
                lensSpec = "35mm变形宽银幕电影镜头，水平拉丝炫光",
                lightingSpec = "暴雨湿滑路面霓虹倒影，青蓝与洋红双色边缘光强对比",
                colorGradeSpec = "高对比赛博青橙洋红调色，深邃暗部",
                promptSuffix = "真人实拍暴雨霓虹夜景，湿润反光地面与雨滴细节，电影级暗夜氛围",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_suspense_low_push",
                name = "悬疑低机位推镜",
                category = PresetCategory.CAMERA_GRAMMAR,
                lensSpec = "28mm广角低机位仰拍，前景遮挡景深压迫",
                lightingSpec = "低键硬光侧逆布光，半脸隐入浓重阴影",
                colorGradeSpec = "冷绿灰悬疑色调，高反差压暗高光",
                promptSuffix = "缓慢压迫感推进镜头，紧张悬疑电影张力，真实面部微表情",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_soft_romantic_closeup",
                name = "柔光浪漫特写",
                category = PresetCategory.CINEMA_LIGHTING,
                lensSpec = "85mm f/1.2人像定焦极浅景深，奶油焦外光斑",
                lightingSpec = "1/4黑柔滤镜散射暖光，眼神光通透柔和",
                colorGradeSpec = "暖粉琥珀浪漫色调，柔和肤色过渡",
                promptSuffix = "真人实拍电影级浪漫特写，自然肌肤纹理与细腻眼神交流，柔光氛围",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_battle_gritty_handheld",
                name = "战损粗粝手摇",
                category = PresetCategory.CAMERA_GRAMMAR,
                lensSpec = "35mm肩扛手摇纪实镜头，呼吸感微晃动",
                lightingSpec = "硝烟火光跳动侧光，尘埃粒子逆光悬浮",
                colorGradeSpec = "漂白旁路低饱和粗粝战损调色，铁锈暗黄与冷灰",
                promptSuffix = "真人实拍战争动作纪实感，汗水尘土与粗粝胶片颗粒，临场冲击力",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_luxury_warm_gold_interior",
                name = "豪门暖金室内",
                category = PresetCategory.GENRE_MOOD,
                lensSpec = "40mm电影定焦，水晶吊灯与落地窗纵深构图",
                lightingSpec = "暖金环境主光配合伦勃朗侧光，高光细腻有质感",
                colorGradeSpec = "香槟暖金与深胡桃木奢华电影调色",
                promptSuffix = "真人实拍豪门都市电影质感，考究材质反光与高级室内空间层次",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_morning_mist_wide",
                name = "晨雾实景广角",
                category = PresetCategory.CINEMA_LIGHTING,
                lensSpec = "24mm广角电影实景镜头，大景深空气透视",
                lightingSpec = "破晓低角度晨光穿透薄雾，柔和自然漫反射",
                colorGradeSpec = "清新冷蓝转淡金晨曦调色，通透自然",
                promptSuffix = "真人实拍自然风光与人物融合，清晨薄雾层次分明，电影开场史诗感",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_psychological_dutch_angle",
                name = "心理压迫荷兰角",
                category = PresetCategory.CAMERA_GRAMMAR,
                lensSpec = "32mm倾斜荷兰角构图，失衡斜线空间透视",
                lightingSpec = "闪烁冷白顶光与深黑硬影交替，压抑逼仄",
                colorGradeSpec = "病态青黄低饱和心理惊悚调色",
                promptSuffix = "倾斜构图强化心理失衡与压迫感，真人实拍细节锐利，窒息紧张氛围",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_memory_soft_overexposed",
                name = "回忆柔焦过曝",
                category = PresetCategory.GENRE_MOOD,
                lensSpec = "50mm复古柔焦镜头，边缘轻微暗角与光晕",
                lightingSpec = "高调逆光轻微过曝，窗纱漫射午后阳光",
                colorGradeSpec = "褪色暖黄怀旧胶片调色，抬高暗部灰阶",
                promptSuffix = "复古胶片回忆质感，柔焦过曝高光溢散，温柔怅惘情绪氛围",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_action_high_fps_track",
                name = "动作高帧跟拍",
                category = PresetCategory.CAMERA_GRAMMAR,
                lensSpec = "28mm稳定器高速贴身跟拍，45度快门锐利定格",
                lightingSpec = "强轮廓背光分离主体，高速动态飞溅物清晰可见",
                colorGradeSpec = "高对比冷钢蓝与炽橙动作大片调色",
                promptSuffix = "高帧率动作电影跟拍质感，凌厉动态张力，清晰肌肉与衣褶运动轨迹",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_interrogation_top_chiaroscuro",
                name = "审讯顶光明暗",
                category = PresetCategory.CINEMA_LIGHTING,
                lensSpec = "50mm中近景对称锁定机位，冷峻克制构图",
                lightingSpec = "单盏钨丝顶光垂直聚光，明暗比悬殊，四周沉入纯黑",
                colorGradeSpec = "极高对比冷灰与昏黄顶光明暗对照",
                promptSuffix = "经典黑色电影审讯室顶光明暗质感，强烈戏剧心理博弈氛围",
                isBuiltIn = true
            ),
            PromptPreset(
                id = "builtin_finale_extreme_wide_freeze",
                name = "终局大远景定格",
                category = PresetCategory.CAMERA_GRAMMAR,
                lensSpec = "21mm超广角大远景，黄金比例史诗留白构图",
                lightingSpec = "暮色黄金时刻长阴影，天际余晖与剪影层次",
                colorGradeSpec = "史诗蓝金暮色胶片调色，沉稳大气",
                promptSuffix = "电影终局大远景史诗定格，人物与宏大环境遥相呼应，余韵悠长",
                isBuiltIn = true
            )
        )

        private val BUILT_IN_PRESET_IDS: Set<String> = BUILT_IN_PRESETS.map { it.id }.toSet()

        fun splitPromptClauses(raw: String): List<String> =
            raw.split(CLAUSE_SPLIT_REGEX)
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        fun parsePresetsJson(json: String): List<PromptPreset> {
            val trimmed = json.trim()
            if (trimmed.isEmpty()) return emptyList()
            return try {
                presetJson.decodeFromString(presetListSerializer, trimmed)
            } catch (_: Exception) {
                emptyList()
            }
        }

        fun encodePresetsJson(presets: List<PromptPreset>): String =
            presetJson.encodeToString(presetListSerializer, presets)
    }
}
