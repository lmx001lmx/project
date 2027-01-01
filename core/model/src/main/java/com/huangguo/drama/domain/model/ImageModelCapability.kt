package com.huangguo.drama.domain.model

/**
 * 生图模型能力描述契约。
 * 统一收口模型家族/ID 正则判定、提示词预算、参考图上限、价格估算与色调参考权重，
 * 避免各模块重复散落 `when (modelFamily)` 与关键字匹配。
 */
interface ImageModelCapability {
    val family: ImageModelFamily
    val promptBudget: Int
    val maxReferenceImagesCap: Int?
    val toneReferenceScore: Int

    fun gptImageGeneration(modelName: String): String?
    fun isAgnesImage(modelName: String): Boolean
    fun isAgnes25Flash(modelName: String): Boolean
    fun supportsAgnesRatioParam(modelName: String): Boolean

    /**
     * 返回 OPENAI_COMPAT 场景下的单次调用估算单价（元）；
     * 返回 null 表示交由 [ImageProviderType] 默认单价回退（如 0.15）。
     */
    fun openAiCompatPricePerCallCny(modelName: String): Double?

    /** 参考图预算收敛：若存在模型级上限（如 Agnes 系列 4 张），则取二者较小值。 */
    fun clampReferenceLimit(configuredLimit: Int): Int {
        val safe = configuredLimit.coerceAtLeast(0)
        val cap = maxReferenceImagesCap ?: return safe
        return minOf(safe, cap)
    }

    /** 供 ComicToneHarmonizer 等模块使用的模型参考优先级分值（3 / 2 / 1）。 */
    fun toneReferenceScoreFor(modelName: String): Int = toneReferenceScore

    /** 供云端自然语言压缩使用的提示词字符预算。 */
    fun promptBudgetFor(modelName: String): Int = promptBudget
}

/**
 * GPT Image 2.6 Sunburst 能力实现：
 * - 1600 字符提示词预算
 * - 无额外参考图上限（遵循用户配置）
 * - 单价 ¥0.24 / 次
 * - 色调对齐优先参考分值 3
 */
object SunburstImageModelCapability : ImageModelCapability {
    override val family: ImageModelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
    override val promptBudget: Int = 1600
    override val maxReferenceImagesCap: Int? = null
    override val toneReferenceScore: Int = 3
    const val PRICE_PER_CALL_CNY: Double = 0.24

    override fun gptImageGeneration(modelName: String): String = "2"

    override fun isAgnesImage(modelName: String): Boolean = false

    override fun isAgnes25Flash(modelName: String): Boolean = false

    override fun supportsAgnesRatioParam(modelName: String): Boolean = false

    override fun openAiCompatPricePerCallCny(modelName: String): Double = PRICE_PER_CALL_CNY
}

/**
 * Agnes Image 2.5 Flash 能力实现：
 * - 1050 字符提示词预算
 * - 参考图保守上限 4 张以防串脸
 * - 单价 ¥0.06 / 次
 * - 支持原生 `ratio` 参数
 * - 色调对齐参考分值 1
 */
object Agnes25FlashImageModelCapability : ImageModelCapability {
    override val family: ImageModelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
    override val promptBudget: Int = 1050
    override val maxReferenceImagesCap: Int = 4
    override val toneReferenceScore: Int = 1
    const val PRICE_PER_CALL_CNY: Double = 0.06

    override fun gptImageGeneration(modelName: String): String? = null

    override fun isAgnesImage(modelName: String): Boolean = true

    override fun isAgnes25Flash(modelName: String): Boolean = true

    override fun supportsAgnesRatioParam(modelName: String): Boolean = true

    override fun openAiCompatPricePerCallCny(modelName: String): Double = PRICE_PER_CALL_CNY
}

/**
 * 通用 / AUTO 动态识别能力实现：
 * 精确保留现有全部正则与关键字回退规则（包括 `gpt-image-1.5`、`gpt-image-2`、
 * `agnes-image-2.0`、`agnes-2.1-flash`、`group/my-gpt-image-mix` 及其他含 `flash` 的模型）。
 */
object GenericImageModelCapability : ImageModelCapability {
    override val family: ImageModelFamily = ImageModelFamily.AUTO
    override val promptBudget: Int = 1200
    override val maxReferenceImagesCap: Int? = null
    override val toneReferenceScore: Int = 2

    override fun gptImageGeneration(modelName: String): String? =
        ImageModelCapabilityRegistry.GPT_IMAGE.find(modelName.trim())?.groupValues?.get(1)

    override fun isAgnesImage(modelName: String): Boolean =
        ImageModelCapabilityRegistry.matchesAgnesImageName(modelName)

    override fun isAgnes25Flash(modelName: String): Boolean =
        isAgnesImage(modelName) && (
            ImageModelCapabilityRegistry.matchesAgnes25Version(modelName) ||
                ImageModelCapabilityRegistry.matchesAgnes21Version(modelName)
            )

    override fun supportsAgnesRatioParam(modelName: String): Boolean =
        isAgnesImage(modelName) && ImageModelCapabilityRegistry.matchesAgnes25Version(modelName)

    override fun openAiCompatPricePerCallCny(modelName: String): Double? {
        val m = modelName.trim().lowercase()
        return when {
            m.contains("sunburst") -> SunburstImageModelCapability.PRICE_PER_CALL_CNY
            isAgnesImage(modelName) -> Agnes25FlashImageModelCapability.PRICE_PER_CALL_CNY
            else -> null
        }
    }

    override fun toneReferenceScoreFor(modelName: String): Int {
        val lower = modelName.trim().lowercase()
        return when {
            lower.contains("gpt-image") || lower.contains("sunburst") -> SunburstImageModelCapability.toneReferenceScore
            isAgnesImage(modelName) -> Agnes25FlashImageModelCapability.toneReferenceScore
            else -> toneReferenceScore
        }
    }

    override fun promptBudgetFor(modelName: String): Int {
        val lower = modelName.trim().lowercase()
        return when {
            lower.contains("sunburst") || lower.contains("gpt-image") -> SunburstImageModelCapability.promptBudget
            isAgnesImage(modelName) -> Agnes25FlashImageModelCapability.promptBudget
            else -> promptBudget
        }
    }
}

object ImageModelCapabilityRegistry {
    /**
     * 与原 `ImageModelConfig.GPT_IMAGE` 逐字符完全一致。
     * 注意：`group/my-gpt-image-mix` 因数字缺失而不匹配，保持 `usesReferenceMask() == true`。
     */
    val GPT_IMAGE: Regex = Regex("""(?:^|[/:])gpt-image-(\d+)(?:[-./:]|$)""", RegexOption.IGNORE_CASE)
    private val AGNES_IMAGE: Regex = Regex("""(?:^|[/:])agnes(?:-?image)?(?:[-./:\d]|$)""", RegexOption.IGNORE_CASE)
    private val AGNES_25_VERSION: Regex = Regex("""(?:^|[^\d])2[._-]?5(?:$|[^\d])""")
    private val AGNES_21_VERSION: Regex = Regex("""(?:^|[^\d])2[._-]?1(?:$|[^\d])""")

    fun matchesAgnesImageName(modelName: String): Boolean {
        val m = modelName.trim()
        return AGNES_IMAGE.containsMatchIn(m) || m.lowercase().contains("agnes-image")
    }

    internal fun matchesAgnes25Version(modelName: String): Boolean =
        AGNES_25_VERSION.containsMatchIn(modelName.trim())

    internal fun matchesAgnes21Version(modelName: String): Boolean =
        AGNES_21_VERSION.containsMatchIn(modelName.trim())

    fun resolve(
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): ImageModelCapability = when (modelFamily) {
        ImageModelFamily.GPT_IMAGE_26_SUNBURST -> SunburstImageModelCapability
        ImageModelFamily.AGNES_IMAGE_25_FLASH -> Agnes25FlashImageModelCapability
        ImageModelFamily.AUTO -> {
            val m = modelName.trim().lowercase()
            when {
                m.contains("sunburst") -> SunburstImageModelCapability
                matchesAgnesImageName(modelName) && matchesAgnes25Version(modelName) -> Agnes25FlashImageModelCapability
                else -> GenericImageModelCapability
            }
        }
    }

    fun resolve(config: ImageModelConfig): ImageModelCapability =
        resolve(config.modelName, config.modelFamily)

    fun gptImageGeneration(
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): String? = resolve(modelName, modelFamily).gptImageGeneration(modelName)

    fun isAgnesImage(
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): Boolean = resolve(modelName, modelFamily).isAgnesImage(modelName)

    fun isAgnes25Flash(
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): Boolean = resolve(modelName, modelFamily).isAgnes25Flash(modelName)

    fun supportsAgnesRatioParam(
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): Boolean = resolve(modelName, modelFamily).supportsAgnesRatioParam(modelName)

    fun clampReferenceLimit(
        configuredLimit: Int,
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): Int {
        val capability = resolve(modelName, modelFamily)
        val safeConfigured = configuredLimit.coerceAtLeast(0)
        return when {
            capability.maxReferenceImagesCap != null -> capability.clampReferenceLimit(safeConfigured)
            modelFamily == ImageModelFamily.AUTO -> {
                if (matchesAgnesImageName(modelName)) {
                    minOf(safeConfigured, Agnes25FlashImageModelCapability.maxReferenceImagesCap)
                } else {
                    safeConfigured
                }
            }
            else -> safeConfigured
        }
    }

    fun promptBudget(
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): Int = resolve(modelName, modelFamily).promptBudgetFor(modelName)

    fun toneReferenceScore(
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): Int = resolve(modelName, modelFamily).toneReferenceScoreFor(modelName)

    fun openAiCompatPricePerCallCny(
        modelName: String,
        modelFamily: ImageModelFamily = ImageModelFamily.AUTO
    ): Double? = resolve(modelName, modelFamily).openAiCompatPricePerCallCny(modelName)
}
