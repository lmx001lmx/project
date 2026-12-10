package com.huangguo.drama.data

import com.huangguo.drama.media.PublishPlatformPreset
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 剧集风格模板数据模型（方案 K：剧集风格模板一键复刻）。
 *
 * 打包项目级视觉风格标签、情绪板提示词、全局随机种子、自定义导演预设 JSON、
 * 默认发布平台规格以及 ASS 字幕字体与字号配置，支持跨项目、跨设备一键复刻。
 */
data class ProjectStyleTemplate(
    val templateVersion: Int = 1,
    val templateId: String,
    val name: String,
    val description: String = "",
    val visualStyleTag: String = "",
    val moodboardPrompt: String = "",
    val globalSeed: Long? = null,
    val customPresetsJson: String = "[]",
    val defaultPlatformName: String = PublishPlatformPreset.BILIBILI_1080P.name,
    val assFontName: String = "Noto Sans CJK SC",
    val assFontSize: Int = 52,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * 剧集风格模板一键复刻管理器。
 *
 * 使用 `org.json.JSONObject` 实现零额外依赖的 JSON 序列化与反序列化，
 * 提供模板导出/导入、原子文件落盘、目录扫描及内置爆款模板库。
 */
object ProjectTemplateManager {

    private const val CURRENT_TEMPLATE_VERSION = 1
    private const val DEFAULT_FONT_NAME = "Noto Sans CJK SC"
    private const val DEFAULT_FONT_SIZE = 52

    /**
     * 将 [ProjectStyleTemplate] 序列化为格式化的 JSON 字符串。
     */
    fun exportTemplateJson(template: ProjectStyleTemplate): String {
        val cleanId = template.templateId.trim()
        val cleanName = template.name.trim()
        require(cleanId.isNotEmpty()) { "模板 ID 不能为空" }
        require(cleanName.isNotEmpty()) { "模板名称不能为空" }

        val obj = JSONObject().apply {
            put("templateVersion", template.templateVersion.coerceAtLeast(1))
            put("templateId", cleanId)
            put("name", cleanName)
            put("description", template.description.trim())
            put("visualStyleTag", template.visualStyleTag.trim())
            put("moodboardPrompt", template.moodboardPrompt.trim())
            put("globalSeed", template.globalSeed ?: JSONObject.NULL)
            put("customPresetsJson", template.customPresetsJson.trim().ifEmpty { "[]" })
            put(
                "defaultPlatformName",
                template.defaultPlatformName.trim().ifEmpty { PublishPlatformPreset.BILIBILI_1080P.name }
            )
            put("assFontName", template.assFontName.trim().ifEmpty { DEFAULT_FONT_NAME })
            put("assFontSize", template.assFontSize.coerceAtLeast(16))
            put("createdAtMs", template.createdAtMs)
        }
        return obj.toString(2)
    }

    /**
     * 从 JSON 字符串反序列化为 [ProjectStyleTemplate]。
     * 若 JSON 损坏、格式非法或缺少必填字段，抛出清晰的 [IllegalArgumentException]。
     */
    fun importTemplateJson(json: String): ProjectStyleTemplate {
        val raw = json.trim()
        if (raw.isEmpty()) {
            throw IllegalArgumentException("模板 JSON 不能为空")
        }

        val obj = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            throw IllegalArgumentException("模板 JSON 解析失败: ${e.message}", e)
        }

        val templateVersion = if (obj.has("templateVersion") && !obj.isNull("templateVersion")) {
            val ver = try {
                obj.getInt("templateVersion")
            } catch (e: JSONException) {
                throw IllegalArgumentException("模板字段 templateVersion 必须是整数", e)
            }
            if (ver < 1) {
                throw IllegalArgumentException("模板版本号 templateVersion 必须大于等于 1: $ver")
            }
            ver
        } else {
            CURRENT_TEMPLATE_VERSION
        }

        val templateId = obj.optString("templateId", "").trim()
        if (templateId.isEmpty()) {
            throw IllegalArgumentException("模板缺少必填字段: templateId")
        }

        val name = obj.optString("name", "").trim()
        if (name.isEmpty()) {
            throw IllegalArgumentException("模板缺少必填字段: name")
        }

        val globalSeed: Long? = if (!obj.has("globalSeed") || obj.isNull("globalSeed")) {
            null
        } else {
            try {
                obj.getLong("globalSeed")
            } catch (e: JSONException) {
                throw IllegalArgumentException("模板字段 globalSeed 必须是长整型或 null", e)
            }
        }

        val assFontSize = if (obj.has("assFontSize") && !obj.isNull("assFontSize")) {
            try {
                obj.getInt("assFontSize").coerceAtLeast(16)
            } catch (e: JSONException) {
                throw IllegalArgumentException("模板字段 assFontSize 必须是整数", e)
            }
        } else {
            DEFAULT_FONT_SIZE
        }

        val createdAtMs = if (obj.has("createdAtMs") && !obj.isNull("createdAtMs")) {
            try {
                obj.getLong("createdAtMs")
            } catch (e: JSONException) {
                throw IllegalArgumentException("模板字段 createdAtMs 必须是长整型时间戳", e)
            }
        } else {
            System.currentTimeMillis()
        }

        val defaultPlatformName = obj.optString(
            "defaultPlatformName",
            PublishPlatformPreset.BILIBILI_1080P.name
        ).trim().ifEmpty { PublishPlatformPreset.BILIBILI_1080P.name }

        val customPresetsJson = obj.optString("customPresetsJson", "[]").trim().ifEmpty { "[]" }
        val assFontName = obj.optString("assFontName", DEFAULT_FONT_NAME).trim().ifEmpty { DEFAULT_FONT_NAME }

        return ProjectStyleTemplate(
            templateVersion = templateVersion,
            templateId = templateId,
            name = name,
            description = obj.optString("description", "").trim(),
            visualStyleTag = obj.optString("visualStyleTag", "").trim(),
            moodboardPrompt = obj.optString("moodboardPrompt", "").trim(),
            globalSeed = globalSeed,
            customPresetsJson = customPresetsJson,
            defaultPlatformName = defaultPlatformName,
            assFontName = assFontName,
            assFontSize = assFontSize,
            createdAtMs = createdAtMs
        )
    }

    /**
     * 将模板原子写入指定文件 [outputFile]。
     */
    fun saveTemplateToFile(template: ProjectStyleTemplate, outputFile: File): File {
        val content = exportTemplateJson(template)
        val parent = outputFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tempFile = File(parent ?: outputFile.absoluteFile.parentFile, "${outputFile.name}.tmp")
        FileOutputStream(tempFile).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.fd.sync()
        }
        try {
            Files.move(
                tempFile.toPath(),
                outputFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tempFile.toPath(),
                outputFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
        return outputFile
    }

    /**
     * 从文件加载并解析 [ProjectStyleTemplate]。
     */
    fun loadTemplateFromFile(file: File): ProjectStyleTemplate {
        require(file.exists() && file.isFile) { "模板文件不存在: ${file.absolutePath}" }
        val raw = file.readText(Charsets.UTF_8)
        return importTemplateJson(raw)
    }

    /**
     * 扫描目录 [templatesDir] 下所有 `.json` 模板文件并按创建时间倒序返回；
     * 损坏文件会被安全跳过，目录不存在时返回空列表。
     */
    fun listSavedTemplates(templatesDir: File): List<ProjectStyleTemplate> {
        if (!templatesDir.exists() || !templatesDir.isDirectory) {
            return emptyList()
        }
        val files = templatesDir.listFiles { file ->
            file.isFile && file.name.endsWith(".json", ignoreCase = true)
        } ?: return emptyList()

        return files.mapNotNull { file ->
            runCatching { loadTemplateFromFile(file) }.getOrNull()
        }.sortedByDescending { it.createdAtMs }
    }

    /**
     * 返回内置爆款剧集风格模板库（至少 3 套）。
     */
    fun builtInTemplates(): List<ProjectStyleTemplate> = listOf(
        ProjectStyleTemplate(
            templateVersion = CURRENT_TEMPLATE_VERSION,
            templateId = "tpl_builtin_cold_moon_wuxia",
            name = "冷月古装电影感",
            description = "清冷月夜轮廓光、青灰低饱和电影调色与古典长廊氛围，适合古装权谋与武侠短剧。",
            visualStyleTag = "冷月古装电影感，青灰冷月调，85mm浅景深，衣袂飘逸实拍质感",
            moodboardPrompt = "Wuxia nocturnal courtyard under cold silver moonlight, desaturated teal-slate cinematic grade, subtle mist over dark roof tiles, 35mm anamorphic film grain",
            globalSeed = 20260815L,
            customPresetsJson = "[]",
            defaultPlatformName = PublishPlatformPreset.BILIBILI_1080P.name,
            assFontName = "Noto Serif CJK SC",
            assFontSize = 52,
            createdAtMs = 1_700_000_001_000L
        ),
        ProjectStyleTemplate(
            templateVersion = CURRENT_TEMPLATE_VERSION,
            templateId = "tpl_builtin_urban_luxury",
            name = "都市豪门高定质感",
            description = "暖金香槟主光搭配建筑硬朗投影与高定面料纹理，适合都市逆袭与豪门情感竖屏短剧。",
            visualStyleTag = "都市豪门高定质感，暖金香槟高级灰，极简建筑光影，肤质通透",
            moodboardPrompt = "Modern luxury penthouse at golden hour overlooking city skyline, warm champagne key light, crisp architectural shadows, tailored couture fabric texture, clean editorial grade",
            globalSeed = 20260901L,
            customPresetsJson = "[]",
            defaultPlatformName = PublishPlatformPreset.DOUYIN_VERTICAL.name,
            assFontName = DEFAULT_FONT_NAME,
            assFontSize = 56,
            createdAtMs = 1_700_000_002_000L
        ),
        ProjectStyleTemplate(
            templateVersion = CURRENT_TEMPLATE_VERSION,
            templateId = "tpl_builtin_cyber_rain",
            name = "赛博雨夜高对比",
            description = "霓虹品红与青蓝双色轮廓光、潮湿反光路面与强纵深广角构图，适合科幻悬疑与末世题材。",
            visualStyleTag = "赛博雨夜高对比，霓虹品红青蓝双色光，潮湿反光柏油路，强纵深感",
            moodboardPrompt = "Rain-soaked cyberpunk neon alley at midnight, high-contrast magenta and cyan rim light, wet asphalt reflections, volumetric fog, 24mm wide dynamic framing",
            globalSeed = 20261024L,
            customPresetsJson = "[]",
            defaultPlatformName = PublishPlatformPreset.YOUTUBE_4K_READY.name,
            assFontName = DEFAULT_FONT_NAME,
            assFontSize = 50,
            createdAtMs = 1_700_000_003_000L
        )
    )
}
