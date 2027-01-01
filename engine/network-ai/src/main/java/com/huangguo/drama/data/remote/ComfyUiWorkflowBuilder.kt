package com.huangguo.drama.data.remote

import com.huangguo.drama.comic.ComicImageBinding
import com.huangguo.drama.comic.ComicReferenceKind
import com.huangguo.drama.domain.model.ComfyUiConditionSource
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.ComfyUiLoraEntry
import com.huangguo.drama.domain.model.ComfyUiRegionalMode
import com.huangguo.drama.domain.model.ComfyUiSeedMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random

data class ComfyUiWorkflowSummary(
    val nodeCount: Int,
    val checkpointNodeId: String = "",
    val positiveNodeId: String = "",
    val negativeNodeId: String = "",
    val samplerNodeId: String = "",
    val hiresSamplerNodeId: String = "",
    val latentNodeId: String = "",
    val saveImageNodeId: String = "",
    val controlNetNodeId: String = "",
    val ipAdapterNodeId: String = "",
    val detectedLoras: List<String> = emptyList(),
    val placeholders: List<String> = emptyList()
) {
    fun describe(): String = buildList {
        add("共 $nodeCount 个节点")
        if (checkpointNodeId.isNotEmpty()) add("底模#$checkpointNodeId")
        if (positiveNodeId.isNotEmpty()) add("正向#$positiveNodeId")
        if (negativeNodeId.isNotEmpty()) add("反向#$negativeNodeId")
        if (samplerNodeId.isNotEmpty()) add("采样#$samplerNodeId")
        if (hiresSamplerNodeId.isNotEmpty()) add("高清二采#$hiresSamplerNodeId")
        if (latentNodeId.isNotEmpty()) add("潜空间#$latentNodeId")
        if (saveImageNodeId.isNotEmpty()) add("输出#$saveImageNodeId")
        if (controlNetNodeId.isNotEmpty()) add("ControlNet#$controlNetNodeId")
        if (ipAdapterNodeId.isNotEmpty()) add("IP-Adapter#$ipAdapterNodeId")
        if (detectedLoras.isNotEmpty()) add("自带LoRA(${detectedLoras.size})")
        if (placeholders.isNotEmpty()) add("占位符(${placeholders.take(4).joinToString(",")})")
    }.joinToString(" · ")
}

data class ComfyUiPromptRequest(
    val config: ComfyUiConfig,
    val modelName: String,
    val positivePrompt: String,
    val negativePrompt: String,
    val size: String,
    val seed: Long? = null,
    val panelIndex: Int = 0,
    val characterNames: List<String> = emptyList(),
    val filenamePrefix: String = "huangguo_comic",
    val controlNetImageName: String? = null,
    val ipAdapterImageNames: List<String> = emptyList(),
    val ipAdapterStyleImageNames: List<String> = emptyList(),
    val ipAdapterIdentityImageNames: List<String> = emptyList(),
    val styleLoraName: String = "",
    val styleLoraWeight: Float = 0.75f,
    val styleIpAdapterWeightOverride: Float? = null,
    val originalImageName: String? = null,
    val maskImageName: String? = null,
    val denoise: Double? = null,
    val regionalSubjectAPrompt: String = "",
    val regionalSubjectBPrompt: String = "",
    val regionalCharacterAIpImageName: String? = null,
    val regionalCharacterBIpImageName: String? = null,
    val forceRegionalMode: ComfyUiRegionalMode? = null,
    /** 参考图槽位绑定说明，写入正向 CLIPTextEncode 的 _meta（不进入 CLIP 文本，0 Token 消耗）。 */
    val referenceBindingsMeta: String = "",
    /** 7 阶着装凌乱度状态：脱卸/半褪镜头自动切换低服饰泄露 IP-Adapter 权重策略。 */
    val wardrobeState: String = ""
)

data class ComfyUiCompiledWorkflow(
    val promptGraph: JsonObject,
    val clientId: String,
    val seed: Long,
    val saveImageNodeId: String,
    val width: Int,
    val height: Int,
    val appliedFeatures: List<String>,
    val notices: List<String>
)

object ComfyUiWorkflowBuilder {
    private val VALID_LATENT_UPSCALE_METHODS = setOf("nearest-exact", "bilinear", "area", "bicubic", "bislerp")

    /**
     * 按长边等比缩放 Hires.fix 目标尺寸，严禁对宽和高各自独立 coerceIn 导致超长竖格横向拉变形。
     */
    fun sanitizeDimensionAlignment(alignTo: Int): Int = when {
        alignTo >= 64 -> 64
        alignTo >= 16 -> 16
        else -> 8
    }

    internal fun alignDimension(value: Int, alignTo: Int, minDim: Int, maxDim: Int): Int {
        val step = sanitizeDimensionAlignment(alignTo)
        val clamped = value.coerceIn(minDim, maxDim)
        val rounded = ((clamped + step / 2) / step) * step
        return rounded.coerceIn(minDim, maxDim)
    }

    fun computeProportionalHiresDimensions(
        width: Int,
        height: Int,
        scale: Float,
        minDim: Int = 256,
        maxDim: Int = 4096,
        alignTo: Int = 8
    ): Pair<Int, Int> {
        val w0 = width.coerceAtLeast(1).toDouble()
        val h0 = height.coerceAtLeast(1).toDouble()
        var sw = w0 * scale
        var sh = h0 * scale
        val maxEdge = maxOf(sw, sh)
        if (maxEdge > maxDim) {
            val factor = maxDim.toDouble() / maxEdge
            sw *= factor
            sh *= factor
        }
        val minEdge = minOf(sw, sh)
        if (minEdge < minDim && minEdge > 0.0) {
            val upFactor = minDim.toDouble() / minEdge
            val maxAfterUp = maxOf(sw * upFactor, sh * upFactor)
            val finalFactor = if (maxAfterUp > maxDim) maxDim.toDouble() / maxOf(sw, sh) else upFactor
            sw *= finalFactor
            sh *= finalFactor
        }
        val step = sanitizeDimensionAlignment(alignTo)
        val minAligned = ((minDim + step - 1) / step) * step
        val maxAligned = (maxDim / step) * step
        val alignedW = alignDimension(sw.roundToInt(), step, minAligned, maxAligned)
        val alignedH = alignDimension(sh.roundToInt(), step, minAligned, maxAligned)
        return alignedW to alignedH
    }

    fun resolveLatentUpscaleMethod(upscalerModel: String, configuredMethod: String): String {
        val fromConfig = configuredMethod.trim().lowercase(Locale.US)
        if (fromConfig in VALID_LATENT_UPSCALE_METHODS) return fromConfig
        val inlineMatch = Regex("""\(([^)]+)\)""").find(upscalerModel)?.groupValues?.getOrNull(1)?.trim()?.lowercase(Locale.US)
        if (inlineMatch != null && inlineMatch in VALID_LATENT_UPSCALE_METHODS) return inlineMatch
        return "bicubic"
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val placeholderRegex = Regex("""\{\{([a-zA-Z0-9_]+)\}\}""")
    private val samplerClasses = setOf("KSampler", "KSamplerAdvanced", "SamplerCustom", "SamplerCustomAdvanced")
    private val checkpointClasses = setOf("CheckpointLoaderSimple", "CheckpointLoader", "UNETLoader")
    private val latentClasses = setOf("EmptyLatentImage", "EmptySD3LatentImage", "EmptyFluxLatentImage")
    private val saveClasses = setOf("SaveImage", "PreviewImage")
    private val controlNetApplyClasses = setOf("ControlNetApplyAdvanced", "ControlNetApply")
    private val ipAdapterClasses = setOf(
        "IPAdapter", "IPAdapterAdvanced", "IPAdapterBatch",
        "IPAdapterApply", "IPAdapterApplyFaceID", "IPAdapterTiled"
    )
    private val loraClasses = setOf("LoraLoader", "LoraLoaderModelOnly")

    fun parseAndValidateWorkflow(rawJson: String): Result<JsonObject> = runCatching {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "工作流 JSON 不能为空" }
        val element = json.parseToJsonElement(trimmed)
        require(element is JsonObject) { "工作流必须是 API 格式的 JSON 对象" }
        require(element.isNotEmpty()) { "工作流节点列表为空" }

        val looksLikeUiExport = element.containsKey("nodes") &&
            element["nodes"] is JsonArray &&
            element.containsKey("links") &&
            element["links"] is JsonArray
        if (looksLikeUiExport) {
            throw IllegalArgumentException(
                "检测到界面格式工作流，请在 ComfyUI 设置中开启 Dev Mode 后使用「Save (API Format)」导出"
            )
        }

        element.forEach { (nodeId, nodeValue) ->
            require(nodeId.isNotBlank()) { "工作流包含空节点 ID" }
            val node = nodeValue as? JsonObject
                ?: throw IllegalArgumentException("节点 #$nodeId 不是 JSON 对象，请确认已导出 API 格式")
            val classType = node["class_type"]?.stringOrNull()?.trim().orEmpty()
            require(classType.isNotEmpty()) { "节点 #$nodeId 缺少有效的 class_type" }
            val inputs = node["inputs"]
            require(inputs is JsonObject) { "节点 #$nodeId 缺少 inputs 对象" }
        }
        element
    }

    fun inspectWorkflow(rawJson: String): Result<ComfyUiWorkflowSummary> =
        parseAndValidateWorkflow(rawJson).map { graph ->
            val nodes = toMutableGraph(graph)
            val roles = resolveRoles(nodes, com.huangguo.drama.domain.model.ComfyUiWorkflowOverrides())
            val loras = nodes.values.filter { it.classType in loraClasses }
                .mapNotNull { it.inputs["lora_name"]?.stringOrNull()?.takeIf(String::isNotBlank) }
                .distinct()
            val placeholders = linkedSetOf<String>()
            placeholderRegex.findAll(rawJson).forEach { placeholders += it.groupValues[1] }
            ComfyUiWorkflowSummary(
                nodeCount = nodes.size,
                checkpointNodeId = roles.checkpointNodeId,
                positiveNodeId = roles.positiveNodeId,
                negativeNodeId = roles.negativeNodeId,
                samplerNodeId = roles.samplerNodeId,
                hiresSamplerNodeId = roles.hiresSamplerNodeId,
                latentNodeId = roles.latentNodeId,
                saveImageNodeId = roles.saveImageNodeId,
                controlNetNodeId = roles.controlNetNodeId,
                ipAdapterNodeId = roles.ipAdapterNodeId,
                detectedLoras = loras,
                placeholders = placeholders.toList()
            )
        }

    fun buildDefaultWorkflow(config: ComfyUiConfig, checkpoint: String): JsonObject {
        val safeCheckpoint = checkpoint.trim().ifBlank { "sd_xl_base_1.0.safetensors" }
        val safeSteps = config.steps.coerceIn(1, 150)
        val safeCfg = config.cfg.finiteCoerceIn(0.5f, 30f, 6.5f).toDouble()
        val safeSampler = config.samplerName.trim().ifBlank { "euler_ancestral" }
        val safeScheduler = config.scheduler.trim().ifBlank { "karras" }
        return buildJsonObject {
            put("3", nodeJson("KSampler") {
                put("seed", 0)
                put("steps", safeSteps)
                put("cfg", safeCfg)
                put("sampler_name", safeSampler)
                put("scheduler", safeScheduler)
                put("denoise", 1.0)
                put("model", link("4", 0))
                put("positive", link("6", 0))
                put("negative", link("7", 0))
                put("latent_image", link("5", 0))
            })
            put("4", nodeJson("CheckpointLoaderSimple") {
                put("ckpt_name", safeCheckpoint)
            })
            put("5", nodeJson("EmptyLatentImage") {
                put("width", 768)
                put("height", 1024)
                put("batch_size", 1)
            })
            put("6", nodeJson("CLIPTextEncode") {
                put("text", "")
                put("clip", link("4", 1))
            })
            put("7", nodeJson("CLIPTextEncode") {
                put("text", "")
                put("clip", link("4", 1))
            })
            put("8", nodeJson("VAEDecode") {
                put("samples", link("3", 0))
                put("vae", link("4", 2))
            })
            put("9", nodeJson("SaveImage") {
                put("filename_prefix", "huangguo_comic")
                put("images", link("8", 0))
            })
        }
    }

    fun selectControlNetReferencePath(
        bindings: List<ComicImageBinding>,
        source: ComfyUiConditionSource
    ): String? {
        fun firstOf(kind: ComicReferenceKind): String? =
            bindings.firstOrNull { it.kind == kind && it.path.isNotBlank() }?.path?.trim()
        return when (source) {
            ComfyUiConditionSource.PREVIOUS_PANEL ->
                firstOf(ComicReferenceKind.PREVIOUS) ?: firstOf(ComicReferenceKind.CROSS_CHAPTER)
            ComfyUiConditionSource.SCENE_REF -> firstOf(ComicReferenceKind.SCENE)
            ComfyUiConditionSource.CHARACTER_REF -> firstOf(ComicReferenceKind.CHARACTER)
            ComfyUiConditionSource.AUTO ->
                firstOf(ComicReferenceKind.PREVIOUS)
                    ?: firstOf(ComicReferenceKind.CROSS_CHAPTER)
                    ?: firstOf(ComicReferenceKind.SCENE)
                    ?: firstOf(ComicReferenceKind.CHARACTER)
        }
    }

    fun selectIpAdapterReferencePaths(
        bindings: List<ComicImageBinding>,
        maxImages: Int
    ): List<String> {
        val safeMax = maxImages.coerceIn(0, 8)
        if (safeMax == 0) return emptyList()
        return bindings
            .filter { !it.mandatory && it.path.isNotBlank() }
            .sortedBy { binding ->
                when (binding.kind) {
                    ComicReferenceKind.STYLE -> if (binding.isPrimary) 0 else 4
                    ComicReferenceKind.CHARACTER -> if (binding.isPrimary) 1 else 5
                    ComicReferenceKind.PREVIOUS -> 2
                    ComicReferenceKind.CROSS_CHAPTER -> 3
                    ComicReferenceKind.PROP -> 4
                    ComicReferenceKind.SCENE -> if (binding.isPrimary) 5 else 6
                    ComicReferenceKind.OTHER -> 7
                }
            }
            .map { it.path.trim() }
            .distinct()
            .take(safeMax)
    }

    /** Split non-mandatory reference paths into (stylePaths, identityAndScenePaths) within maxImages. */
    fun splitIpAdapterReferencePaths(
        bindings: List<ComicImageBinding>,
        maxImages: Int
    ): Pair<List<String>, List<String>> {
        val safeMax = maxImages.coerceIn(0, 8)
        if (safeMax == 0) return emptyList<String>() to emptyList()
        val ordered = bindings
            .filter { !it.mandatory && it.path.isNotBlank() }
            .sortedBy { binding ->
                when (binding.kind) {
                    ComicReferenceKind.STYLE -> if (binding.isPrimary) 0 else 4
                    ComicReferenceKind.CHARACTER -> if (binding.isPrimary) 1 else 5
                    ComicReferenceKind.PREVIOUS -> 2
                    ComicReferenceKind.CROSS_CHAPTER -> 3
                    ComicReferenceKind.PROP -> 4
                    ComicReferenceKind.SCENE -> if (binding.isPrimary) 5 else 6
                    ComicReferenceKind.OTHER -> 7
                }
            }
        val seen = LinkedHashSet<String>()
        val stylePaths = mutableListOf<String>()
        val identityPaths = mutableListOf<String>()
        for (binding in ordered) {
            if (seen.size >= safeMax) break
            val clean = binding.path.trim()
            if (!seen.add(clean)) continue
            if (binding.kind == ComicReferenceKind.STYLE) stylePaths += clean
            else identityPaths += clean
        }
        return stylePaths to identityPaths
    }

    fun resolveSeed(config: ComfyUiConfig, requestedSeed: Long?, panelIndex: Int): Long {
        val safeIndex = panelIndex.coerceAtLeast(0).toLong()
        val base = (requestedSeed ?: 0L).coerceAtLeast(0L)
        return when (config.seedMode) {
            ComfyUiSeedMode.LOCKED -> base
            ComfyUiSeedMode.INCREMENT -> if (safeIndex > Long.MAX_VALUE - base) Long.MAX_VALUE else base + safeIndex
            ComfyUiSeedMode.RANDOM -> Random.nextLong(1L, Int.MAX_VALUE.toLong())
        }
    }

    fun parseAlignedDimensions(size: String, alignTo: Int = 8): Pair<Int, Int> {
        val match = Regex("""(\d+)\s*[xX*]\s*(\d+)""").find(size.trim())
        val rawW = match?.groupValues?.get(1)?.toIntOrNull() ?: 768
        val rawH = match?.groupValues?.get(2)?.toIntOrNull() ?: 1024
        val step = sanitizeDimensionAlignment(alignTo)
        val minAligned = ((256 + step - 1) / step) * step
        val maxAligned = (2880 / step) * step
        return alignDimension(rawW, step, minAligned, maxAligned) to alignDimension(rawH, step, minAligned, maxAligned)
    }

    fun applicableLoras(config: ComfyUiConfig, characterNames: List<String>): List<ComfyUiLoraEntry> {
        val charSet = characterNames.map { it.trim().lowercase(Locale.ROOT) }.filter(String::isNotEmpty).toSet()
        return config.loras.filter { lora ->
            if (!lora.enabled || lora.name.isBlank()) return@filter false
            val targetChar = lora.characterName.trim().lowercase(Locale.ROOT)
            targetChar.isEmpty() || targetChar in charSet
        }
    }

    fun compile(request: ComfyUiPromptRequest): ComfyUiCompiledWorkflow {
        val config = request.config
        val checkpoint = config.checkpointName.trim().ifBlank { request.modelName.trim() }
        val effectiveAlign = sanitizeDimensionAlignment(config.dimensionAlignment)
        val (width, height) = parseAlignedDimensions(request.size, effectiveAlign)
        val effectiveSeed = resolveSeed(config, request.seed, request.panelIndex)
        val safePrefix = request.filenamePrefix.trim()
            .replace('\\', '/')
            .split('/')
            .map { it.replace(Regex("[^A-Za-z0-9._-]"), "_") }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/")
            .ifBlank { "huangguo_comic" }
        val appliedFeatures = mutableListOf<String>()
        val notices = mutableListOf<String>()

        val baseGraph = if (config.workflowJson.isNotBlank()) {
            appliedFeatures += "CustomWorkflow"
            parseAndValidateWorkflow(config.workflowJson).getOrThrow()
        } else {
            buildDefaultWorkflow(config, checkpoint)
        }

        val nodes = toMutableGraph(baseGraph)
        val hasCustomWorkflow = config.workflowJson.isNotBlank()
        val idGen = NodeIdGenerator(nodes.keys)

        val placeholders = mutableMapOf(
            "positive_prompt" to request.positivePrompt,
            "negative_prompt" to request.negativePrompt,
            "checkpoint" to checkpoint,
            "sampler_name" to config.samplerName.trim().ifBlank { "euler_ancestral" },
            "scheduler" to config.scheduler.trim().ifBlank { "karras" },
            "filename_prefix" to safePrefix
        )
        request.controlNetImageName?.takeIf(String::isNotBlank)?.let { placeholders["controlnet_image"] = it }
        request.ipAdapterImageNames.forEachIndexed { idx, img ->
            placeholders["ipadapter_image_${idx + 1}"] = img
        }
        val safeCfg = config.cfg.finiteCoerceIn(0.5f, 30f, 6.5f).toDouble()
        val numericPlaceholders = mutableMapOf<String, Number>(
            "seed" to effectiveSeed,
            "width" to width,
            "height" to height,
            "steps" to config.steps.coerceIn(1, 150),
            "cfg" to safeCfg,
            "denoise" to (request.denoise ?: 1.0).finiteCoerceIn(0.05, 1.0, 1.0)
        )
        val substitutedTokens = substitutePlaceholders(nodes, placeholders, numericPlaceholders)
        if (substitutedTokens.isNotEmpty()) appliedFeatures += "Placeholders"

        val roles = resolveRoles(nodes, config.overrides)
        val usesPositivePlaceholder = "positive_prompt" in substitutedTokens
        val usesNegativePlaceholder = "negative_prompt" in substitutedTokens
        val usesSeedPlaceholder = "seed" in substitutedTokens

        // Checkpoint override (when not placeholder-driven or custom checkpoint explicitly set).
        if (roles.checkpointNodeId.isNotEmpty() && checkpoint.isNotEmpty() && "checkpoint" !in substitutedTokens) {
            val ckptNode = nodes[roles.checkpointNodeId]
            if (ckptNode != null && (!hasCustomWorkflow || config.checkpointName.isNotBlank())) {
                if (ckptNode.inputs.containsKey("ckpt_name")) {
                    ckptNode.inputs["ckpt_name"] = JsonPrimitive(checkpoint)
                } else if (ckptNode.inputs.containsKey("unet_name")) {
                    ckptNode.inputs["unet_name"] = JsonPrimitive(checkpoint)
                }
            }
        }

        // Prompts
        if (roles.positiveNodeId.isNotEmpty() && !usesPositivePlaceholder) {
            nodes[roles.positiveNodeId]?.let { node ->
                when {
                    node.inputs.containsKey("text") -> node.inputs["text"] = JsonPrimitive(request.positivePrompt)
                    node.inputs.containsKey("text_g") -> {
                        node.inputs["text_g"] = JsonPrimitive(request.positivePrompt)
                        node.inputs["text_l"] = JsonPrimitive(request.positivePrompt)
                    }
                }
            }
        }
        if (roles.negativeNodeId.isNotEmpty() && !usesNegativePlaceholder) {
            nodes[roles.negativeNodeId]?.let { node ->
                when {
                    node.inputs.containsKey("text") -> node.inputs["text"] = JsonPrimitive(request.negativePrompt)
                    node.inputs.containsKey("text_g") -> {
                        node.inputs["text_g"] = JsonPrimitive(request.negativePrompt)
                        node.inputs["text_l"] = JsonPrimitive(request.negativePrompt)
                    }
                }
            }
        }

        // Dimensions
        if (roles.latentNodeId.isNotEmpty()) {
            nodes[roles.latentNodeId]?.let { node ->
                if (node.inputs.containsKey("width") && "width" !in substitutedTokens) {
                    node.inputs["width"] = JsonPrimitive(width)
                }
                if (node.inputs.containsKey("height") && "height" !in substitutedTokens) {
                    node.inputs["height"] = JsonPrimitive(height)
                }
            }
        }

        // Primary sampler settings & seed lock
        appliedFeatures += "Seed=${config.seedMode.name}:$effectiveSeed"
        if (roles.samplerNodeId.isNotEmpty()) {
            nodes[roles.samplerNodeId]?.let { sampler ->
                if (!usesSeedPlaceholder) {
                    if (sampler.inputs.containsKey("seed")) sampler.inputs["seed"] = JsonPrimitive(effectiveSeed)
                    if (sampler.inputs.containsKey("noise_seed")) sampler.inputs["noise_seed"] = JsonPrimitive(effectiveSeed)
                }
                if (!hasCustomWorkflow) {
                    sampler.inputs["steps"] = JsonPrimitive(config.steps.coerceIn(1, 150))
                    sampler.inputs["cfg"] = JsonPrimitive(safeCfg)
                    sampler.inputs["sampler_name"] = JsonPrimitive(config.samplerName.trim().ifBlank { "euler_ancestral" })
                    sampler.inputs["scheduler"] = JsonPrimitive(config.scheduler.trim().ifBlank { "karras" })
                }
                request.denoise?.let { d ->
                    if (sampler.inputs.containsKey("denoise")) {
                        sampler.inputs["denoise"] = JsonPrimitive(d.finiteCoerceIn(0.05, 1.0, 1.0))
                    }
                }
            }
        }

        // SaveImage filename prefix
        if (roles.saveImageNodeId.isNotEmpty() && "filename_prefix" !in substitutedTokens) {
            nodes[roles.saveImageNodeId]?.let { saveNode ->
                if (saveNode.inputs.containsKey("filename_prefix")) {
                    saveNode.inputs["filename_prefix"] = JsonPrimitive(safePrefix)
                }
            }
        }

        // Character & Style LoRA chaining (including style-pack LoRA when provided)
        val baseLoras = applicableLoras(config, request.characterNames)
        val styleLoraName = request.styleLoraName.trim()
        val activeLoras = if (styleLoraName.isNotEmpty() && baseLoras.none { it.name.trim().equals(styleLoraName, ignoreCase = true) }) {
            val safeStyleLoraW = request.styleLoraWeight.finiteCoerceIn(-2f, 2f, 0.75f)
            baseLoras + ComfyUiLoraEntry(
                name = styleLoraName,
                modelWeight = safeStyleLoraW,
                clipWeight = safeStyleLoraW,
                enabled = true
            )
        } else {
            baseLoras
        }
        if (activeLoras.isNotEmpty() && roles.checkpointNodeId.isEmpty()) {
            notices += "已启用 LoRA(${activeLoras.size})，但当前工作流未识别到底模加载节点，已跳过注入"
        } else if (activeLoras.isNotEmpty() && roles.checkpointNodeId.isNotEmpty()) {
            val baseModelSource = roles.checkpointNodeId
            val originalModelLink = link(baseModelSource, 0)
            val originalClipLink = link(baseModelSource, 1)
            val hasClip = nodes[baseModelSource]?.classType != "UNETLoader"
            var currentModelLink = originalModelLink
            var currentClipLink = originalClipLink
            val createdLoraIds = mutableSetOf<String>()

            activeLoras.forEach { lora ->
                val loraId = idGen.next()
                createdLoraIds += loraId
                val classType = if (hasClip) "LoraLoader" else "LoraLoaderModelOnly"
                val inputs = linkedMapOf<String, JsonElement>(
                    "lora_name" to JsonPrimitive(lora.name.trim()),
                    "strength_model" to JsonPrimitive(lora.modelWeight.finiteCoerceIn(-2f, 2f, 0.8f).toDouble()),
                    "model" to currentModelLink
                )
                if (hasClip) {
                    inputs["strength_clip"] = JsonPrimitive(lora.clipWeight.finiteCoerceIn(-2f, 2f, 0.8f).toDouble())
                    inputs["clip"] = currentClipLink
                }
                nodes[loraId] = MutableNode(classType, inputs)
                currentModelLink = link(loraId, 0)
                if (hasClip) currentClipLink = link(loraId, 1)
            }

            // Rewire downstream nodes pointing to baseModelSource outputs to the end of the LoRA chain.
            nodes.forEach { (id, node) ->
                if (id in createdLoraIds) return@forEach
                node.inputs.keys.toList().forEach { key ->
                    val value = node.inputs[key]
                    if (isLinkTo(value, baseModelSource, 0)) node.inputs[key] = currentModelLink
                    else if (hasClip && isLinkTo(value, baseModelSource, 1)) node.inputs[key] = currentClipLink
                }
            }
            appliedFeatures += "LoRA(${activeLoras.size})"
        }

        // Optional CLIP Skip (CLIPSetLastLayer) — auto -2 for Illustrious/NoobAI/Pony/SDXL anime checkpoints when clipSkip == 0
        val resolvedClipSkip = when {
            config.clipSkip >= 2 -> config.clipSkip.coerceAtMost(12)
            config.clipSkip == 1 -> 0 // explicitly disabled
            config.clipSkip < 0 -> (-config.clipSkip).coerceIn(2, 12)
            else -> if (ComfyDanbooruTagCompiler.detectModelFamily(checkpoint) != ComfyDanbooruTagCompiler.ModelFamily.GENERAL) 2 else 0
        }
        val alreadyHasClipSkip = nodes.values.any { it.classType == "CLIPSetLastLayer" }
        if (resolvedClipSkip >= 2 && !alreadyHasClipSkip) {
            val baseClipLink = resolveClipLink(nodes, roles.positiveNodeId, roles.checkpointNodeId)
            if (baseClipLink != null) {
                val clipSkipId = idGen.next()
                val sourceNodeId = (baseClipLink as? JsonArray)?.getOrNull(0)?.let { (it as? JsonPrimitive)?.contentOrNull }
                val sourceSlot = (baseClipLink as? JsonArray)?.getOrNull(1)?.let { (it as? JsonPrimitive)?.intOrNull } ?: 1
                nodes[clipSkipId] = MutableNode(
                    "CLIPSetLastLayer",
                    linkedMapOf(
                        "clip" to baseClipLink,
                        "stop_at_clip_layer" to JsonPrimitive(-resolvedClipSkip)
                    )
                )
                val skipOut = link(clipSkipId, 0)
                if (sourceNodeId != null) {
                    nodes.forEach { (id, node) ->
                        if (id == clipSkipId) return@forEach
                        node.inputs.keys.toList().forEach { key ->
                            if (key == "clip" && isLinkTo(node.inputs[key], sourceNodeId, sourceSlot)) {
                                node.inputs[key] = skipOut
                            }
                        }
                    }
                }
                appliedFeatures += "ClipSkip(-$resolvedClipSkip)"
            }
        }

        // Optional Inpaint (region edit)
        val hasInpaint = !request.originalImageName.isNullOrBlank() && !request.maskImageName.isNullOrBlank()
        if (hasInpaint) {
            val samplerNode = nodes[roles.samplerNodeId]
            val vaeLink = resolveVaeLink(nodes, roles.checkpointNodeId)
            when {
                samplerNode == null ->
                    notices += "当前工作流未找到采样器节点，已跳过原生局部重绘注入"
                vaeLink == null ->
                    notices += "当前工作流缺少可用的 VAE 节点（UNETLoader 需搭配 VAELoader），已跳过原生局部重绘注入"
                else -> {
                    val origId = idGen.next()
                    val maskLoadId = idGen.next()
                    val maskConvId = idGen.next()
                    val encodeId = idGen.next()
                    nodes[origId] = MutableNode("LoadImage", linkedMapOf("image" to JsonPrimitive(request.originalImageName!!.trim())))
                    nodes[maskLoadId] = MutableNode("LoadImage", linkedMapOf("image" to JsonPrimitive(request.maskImageName!!.trim())))
                    nodes[maskConvId] = MutableNode(
                        "ImageToMask",
                        linkedMapOf("image" to link(maskLoadId, 0), "channel" to JsonPrimitive("red"))
                    )
                    nodes[encodeId] = MutableNode(
                        "VAEEncodeForInpaint",
                        linkedMapOf(
                            "pixels" to link(origId, 0),
                            "vae" to vaeLink,
                            "mask" to link(maskConvId, 0),
                            "grow_mask_by" to JsonPrimitive(6)
                        )
                    )
                    samplerNode.inputs["latent_image"] = link(encodeId, 0)
                    if (request.denoise == null && (samplerNode.inputs["denoise"]?.doubleOrNull() ?: 1.0) >= 0.99) {
                        samplerNode.inputs["denoise"] = JsonPrimitive(0.85)
                    }
                    appliedFeatures += "Inpaint"
                }
            }
        }

        // Dual-character Regional Prompting (ConditioningSetMask + FeatherMask + ConditioningCombine)
        val effectiveRegionalMode = request.forceRegionalMode ?: config.regional.mode
        var regionalMaskALink: JsonElement? = null
        var regionalMaskBLink: JsonElement? = null
        val hasRegionalPrompts = effectiveRegionalMode != ComfyUiRegionalMode.OFF &&
            request.regionalSubjectAPrompt.isNotBlank() &&
            request.regionalSubjectBPrompt.isNotBlank()
        val hasRegionalIpImgs = effectiveRegionalMode != ComfyUiRegionalMode.OFF &&
            config.regional.bindPerCharacterIpAdapter &&
            !request.regionalCharacterAIpImageName.isNullOrBlank() &&
            !request.regionalCharacterBIpImageName.isNullOrBlank()
        if (hasRegionalPrompts || hasRegionalIpImgs) {
            val splitRatio = config.regional.splitRatio.finiteCoerceIn(0.25f, 0.75f, 0.5f)
            val overlapRatio = config.regional.overlapRatio.finiteCoerceIn(0f, 0.25f, 0.08f)
            val feather = config.regional.featherPx.coerceIn(0, 256)
            val condStrength = config.regional.condStrength.finiteCoerceIn(0.1f, 1.5f, 0.85f).toDouble()
            val setCondArea = if (config.regional.setCondArea == "mask bounds") "mask bounds" else "default"
            val bgId = idGen.next()
            nodes[bgId] = MutableNode(
                "SolidMask",
                linkedMapOf("value" to JsonPrimitive(0.0), "width" to JsonPrimitive(width), "height" to JsonPrimitive(height))
            )
            val spec = when (effectiveRegionalMode) {
                ComfyUiRegionalMode.LEFT_RIGHT -> {
                    val overlapW = ((width * overlapRatio).roundToInt() / effectiveAlign * effectiveAlign).coerceAtLeast(0)
                    val splitW = ((width * splitRatio).roundToInt() / effectiveAlign * effectiveAlign).coerceIn(64, width - 64)
                    val aw = (splitW + overlapW).coerceAtMost(width)
                    val bx = (splitW - overlapW).coerceAtLeast(0)
                    SplitRegionSpec(aw, height, bx, 0, width - bx, height, feather, 0, feather, 0)
                }
                ComfyUiRegionalMode.TOP_BOTTOM -> {
                    val overlapH = ((height * overlapRatio).roundToInt() / effectiveAlign * effectiveAlign).coerceAtLeast(0)
                    val splitH = ((height * splitRatio).roundToInt() / effectiveAlign * effectiveAlign).coerceIn(64, height - 64)
                    val ah = (splitH + overlapH).coerceAtMost(height)
                    val by = (splitH - overlapH).coerceAtLeast(0)
                    SplitRegionSpec(width, ah, 0, by, width, height - by, 0, feather, 0, feather)
                }
                ComfyUiRegionalMode.OFF -> SplitRegionSpec(width, height, 0, 0, width, height, 0, 0, 0, 0)
            }
            fun buildRegionMask(w: Int, h: Int, x: Int, y: Int, left: Int, top: Int, right: Int, bottom: Int): JsonElement {
                val fgId = idGen.next()
                val compId = idGen.next()
                nodes[fgId] = MutableNode(
                    "SolidMask",
                    linkedMapOf("value" to JsonPrimitive(1.0), "width" to JsonPrimitive(w), "height" to JsonPrimitive(h))
                )
                nodes[compId] = MutableNode(
                    "MaskComposite",
                    linkedMapOf(
                        "destination" to link(bgId, 0),
                        "source" to link(fgId, 0),
                        "x" to JsonPrimitive(x),
                        "y" to JsonPrimitive(y),
                        "operation" to JsonPrimitive("add")
                    )
                )
                return if (left > 0 || top > 0 || right > 0 || bottom > 0) {
                    val featherId = idGen.next()
                    nodes[featherId] = MutableNode(
                        "FeatherMask",
                        linkedMapOf(
                            "mask" to link(compId, 0),
                            "left" to JsonPrimitive(left),
                            "top" to JsonPrimitive(top),
                            "right" to JsonPrimitive(right),
                            "bottom" to JsonPrimitive(bottom)
                        )
                    )
                    link(featherId, 0)
                } else {
                    link(compId, 0)
                }
            }
            val maskA = buildRegionMask(spec.aw, spec.ah, 0, 0, 0, 0, spec.fRight, spec.fBottom)
            val maskB = buildRegionMask(spec.bw, spec.bh, spec.bx, spec.by, spec.fLeft, spec.fTop, 0, 0)
            regionalMaskALink = maskA
            regionalMaskBLink = maskB

            if (hasRegionalPrompts && roles.samplerNodeId.isNotEmpty()) {
                val sampler = nodes[roles.samplerNodeId]
                val basePosLink = sampler?.inputs?.get("positive")
                val clipLink = resolveClipLink(nodes, roles.positiveNodeId, roles.checkpointNodeId)
                if (sampler != null && basePosLink != null && clipLink != null) {
                    val encAId = idGen.next()
                    val encBId = idGen.next()
                    val maskCondAId = idGen.next()
                    val maskCondBId = idGen.next()
                    val combineABId = idGen.next()
                    val combineBaseId = idGen.next()
                    val family = ComfyDanbooruTagCompiler.detectModelFamily(checkpoint)
                    fun compileRegional(raw: String, label: String): String {
                        val (tags, dropped) = ComfyDanbooruTagCompiler.compileRegionalTags(
                            modelName = checkpoint,
                            rawText = raw,
                            includeLightCensoring = config.includeLightCensoringTags
                        )
                        if (dropped) {
                            notices += "分域提示词[$label]未命中英文 Tag 词典，已跳过纯中文原文以避免浪费 CLIP Token（建议在角色设定补充英文外貌标签）"
                        }
                        return if (family == ComfyDanbooruTagCompiler.ModelFamily.GENERAL) raw.trim() else tags
                    }
                    nodes[encAId] = MutableNode(
                        "CLIPTextEncode",
                        linkedMapOf("text" to JsonPrimitive(compileRegional(request.regionalSubjectAPrompt, "A")), "clip" to clipLink)
                    )
                    nodes[encBId] = MutableNode(
                        "CLIPTextEncode",
                        linkedMapOf("text" to JsonPrimitive(compileRegional(request.regionalSubjectBPrompt, "B")), "clip" to clipLink)
                    )
                    nodes[maskCondAId] = MutableNode(
                        "ConditioningSetMask",
                        linkedMapOf(
                            "conditioning" to link(encAId, 0),
                            "mask" to maskA,
                            "strength" to JsonPrimitive(condStrength),
                            "set_cond_area" to JsonPrimitive(setCondArea)
                        )
                    )
                    nodes[maskCondBId] = MutableNode(
                        "ConditioningSetMask",
                        linkedMapOf(
                            "conditioning" to link(encBId, 0),
                            "mask" to maskB,
                            "strength" to JsonPrimitive(condStrength),
                            "set_cond_area" to JsonPrimitive(setCondArea)
                        )
                    )
                    nodes[combineABId] = MutableNode(
                        "ConditioningCombine",
                        linkedMapOf("conditioning_1" to link(maskCondAId, 0), "conditioning_2" to link(maskCondBId, 0))
                    )
                    nodes[combineBaseId] = MutableNode(
                        "ConditioningCombine",
                        linkedMapOf("conditioning_1" to basePosLink, "conditioning_2" to link(combineABId, 0))
                    )
                    sampler.inputs["positive"] = link(combineBaseId, 0)
                    if (roles.hiresSamplerNodeId.isNotEmpty()) {
                        nodes[roles.hiresSamplerNodeId]?.let { hs -> hs.inputs["positive"] = link(combineBaseId, 0) }
                    }
                    appliedFeatures += "Regional(${effectiveRegionalMode.name})"
                } else {
                    notices += "已开启双人分域提示词，但当前工作流缺少 CLIP 或采样器 positive 连线，已跳过"
                }
            }
        }

        // Optional ControlNet (primary + optional secondary stacking e.g. Depth + Lineart)
        var injectedControlNetImageNodeId: String? = null
        if (config.controlNet.enabled) {
            val cnImage = request.controlNetImageName?.trim().orEmpty()
            val existingCn = nodes[roles.controlNetNodeId]
            val cnStrength = config.controlNet.strength.finiteCoerceIn(0f, 2f, 0.65f).toDouble()
            val (cnStart, cnEnd) = orderedRange(config.controlNet.startPercent, config.controlNet.endPercent, 0f, 0.8f)
            if (cnImage.isEmpty()) {
                notices += "ControlNet 已开启，但当前分格无匹配条件参考图，已跳过"
            } else if (existingCn != null) {
                existingCn.inputs["strength"] = JsonPrimitive(cnStrength)
                if (existingCn.inputs.containsKey("start_percent")) {
                    existingCn.inputs["start_percent"] = JsonPrimitive(cnStart.toDouble())
                }
                if (existingCn.inputs.containsKey("end_percent")) {
                    existingCn.inputs["end_percent"] = JsonPrimitive(cnEnd.toDouble())
                }
                if ("controlnet_image" in substitutedTokens) {
                    appliedFeatures += "ControlNet"
                } else {
                    val upstreamLoad = findUpstreamLoadImage(nodes, existingCn.inputs["image"])
                    if (upstreamLoad != null) {
                        upstreamLoad.inputs["image"] = JsonPrimitive(cnImage)
                        appliedFeatures += "ControlNet"
                    } else {
                        notices += "自定义 ControlNet 节点未找到上游 LoadImage，已跳过条件参考图替换"
                    }
                }
            } else if ("controlnet_image" in substitutedTokens) {
                appliedFeatures += "ControlNet"
            } else if (config.controlNet.modelName.isBlank()) {
                notices += "ControlNet 已开启，但未填写模型文件名，已跳过自动注入"
            } else if (roles.samplerNodeId.isNotEmpty()) {
                val sampler = nodes[roles.samplerNodeId]
                val posLink = sampler?.inputs?.get("positive")
                val negLink = sampler?.inputs?.get("negative")
                if (posLink != null && negLink != null) {
                    val loaderId = idGen.next()
                    val imgId = idGen.next()
                    val applyId = idGen.next()
                    nodes[loaderId] = MutableNode(
                        "ControlNetLoader",
                        linkedMapOf("control_net_name" to JsonPrimitive(config.controlNet.modelName.trim()))
                    )
                    nodes[imgId] = MutableNode(
                        "LoadImage",
                        linkedMapOf("image" to JsonPrimitive(cnImage))
                    )
                    injectedControlNetImageNodeId = imgId
                    val preproc = config.controlNet.preprocessor
                    val conditionImageLink: JsonElement = if (preproc != ComfyUiControlNetPreprocessor.NONE) {
                        val preId = idGen.next()
                        val preInputs = linkedMapOf<String, JsonElement>("image" to link(imgId, 0))
                        if (preproc == ComfyUiControlNetPreprocessor.CANNY) {
                            preInputs["low_threshold"] = JsonPrimitive(0.35)
                            preInputs["high_threshold"] = JsonPrimitive(0.75)
                        } else {
                            val preRes = ((minOf(width, height).coerceIn(512, 1024) + 32) / 64 * 64).coerceIn(512, 1024)
                            preInputs["resolution"] = JsonPrimitive(preRes)
                        }
                        nodes[preId] = MutableNode(preproc.nodeClass, preInputs)
                        link(preId, 0)
                    } else {
                        link(imgId, 0)
                    }
                    nodes[applyId] = MutableNode(
                        "ControlNetApplyAdvanced",
                        linkedMapOf(
                            "positive" to posLink,
                            "negative" to negLink,
                            "control_net" to link(loaderId, 0),
                            "image" to conditionImageLink,
                            "strength" to JsonPrimitive(cnStrength),
                            "start_percent" to JsonPrimitive(cnStart.toDouble()),
                            "end_percent" to JsonPrimitive(cnEnd.toDouble())
                        )
                    )
                    sampler.inputs["positive"] = link(applyId, 0)
                    sampler.inputs["negative"] = link(applyId, 1)
                    if (roles.hiresSamplerNodeId.isNotEmpty()) {
                        nodes[roles.hiresSamplerNodeId]?.let { hs ->
                            hs.inputs["positive"] = link(applyId, 0)
                            hs.inputs["negative"] = link(applyId, 1)
                        }
                    }
                    appliedFeatures += if (preproc != ComfyUiControlNetPreprocessor.NONE) {
                        "ControlNet(${preproc.nodeClass})"
                    } else {
                        "ControlNet"
                    }
                } else {
                    notices += "ControlNet 已开启，但当前工作流缺少正反向条件连线，已跳过自动注入"
                }
            } else {
                notices += "ControlNet 已开启，但当前工作流未找到采样器节点，已跳过自动注入"
            }
        }

        // Optional Secondary ControlNet (e.g. Depth + Lineart multi-stacking)
        if (config.secondaryControlNet.enabled) {
            val sec = config.secondaryControlNet
            val cnImage = request.controlNetImageName?.trim().orEmpty()
            when {
                cnImage.isEmpty() ->
                    notices += "ControlNet #2 已开启，但当前分格无条件参考图，已跳过"
                sec.modelName.isBlank() ->
                    notices += "ControlNet #2 已开启，但未填写模型文件名，已跳过"
                roles.samplerNodeId.isEmpty() ->
                    notices += "ControlNet #2 已开启，但当前工作流未找到采样器节点，已跳过"
                else -> {
                    val sampler = nodes[roles.samplerNodeId]
                    val posLink = sampler?.inputs?.get("positive")
                    val negLink = sampler?.inputs?.get("negative")
                    if (sampler != null && posLink != null && negLink != null) {
                        val imgNodeId = injectedControlNetImageNodeId ?: idGen.next().also { newId ->
                            nodes[newId] = MutableNode("LoadImage", linkedMapOf("image" to JsonPrimitive(cnImage)))
                            injectedControlNetImageNodeId = newId
                        }
                        val secLoaderId = idGen.next()
                        val secApplyId = idGen.next()
                        val secStrength = sec.strength.finiteCoerceIn(0f, 2f, 0.55f).toDouble()
                        val (secStart, secEnd) = orderedRange(sec.startPercent, sec.endPercent, 0f, 0.75f)
                        nodes[secLoaderId] = MutableNode(
                            "ControlNetLoader",
                            linkedMapOf("control_net_name" to JsonPrimitive(sec.modelName.trim()))
                        )
                        val secPreproc = sec.preprocessor
                        val secCondImgLink: JsonElement = if (secPreproc != ComfyUiControlNetPreprocessor.NONE) {
                            val preId = idGen.next()
                            val preInputs = linkedMapOf<String, JsonElement>("image" to link(imgNodeId, 0))
                            if (secPreproc == ComfyUiControlNetPreprocessor.CANNY) {
                                preInputs["low_threshold"] = JsonPrimitive(0.35)
                                preInputs["high_threshold"] = JsonPrimitive(0.75)
                            } else {
                                val preRes = ((minOf(width, height).coerceIn(512, 1024) + 32) / 64 * 64).coerceIn(512, 1024)
                                preInputs["resolution"] = JsonPrimitive(preRes)
                            }
                            nodes[preId] = MutableNode(secPreproc.nodeClass, preInputs)
                            link(preId, 0)
                        } else {
                            link(imgNodeId, 0)
                        }
                        nodes[secApplyId] = MutableNode(
                            "ControlNetApplyAdvanced",
                            linkedMapOf(
                                "positive" to posLink,
                                "negative" to negLink,
                                "control_net" to link(secLoaderId, 0),
                                "image" to secCondImgLink,
                                "strength" to JsonPrimitive(secStrength),
                                "start_percent" to JsonPrimitive(secStart.toDouble()),
                                "end_percent" to JsonPrimitive(secEnd.toDouble())
                            )
                        )
                        sampler.inputs["positive"] = link(secApplyId, 0)
                        sampler.inputs["negative"] = link(secApplyId, 1)
                        if (roles.hiresSamplerNodeId.isNotEmpty()) {
                            nodes[roles.hiresSamplerNodeId]?.let { hs ->
                                hs.inputs["positive"] = link(secApplyId, 0)
                                hs.inputs["negative"] = link(secApplyId, 1)
                            }
                        }
                        appliedFeatures += if (secPreproc != ComfyUiControlNetPreprocessor.NONE) {
                            "ControlNet2(${secPreproc.nodeClass})"
                        } else {
                            "ControlNet2"
                        }
                    } else {
                        notices += "ControlNet #2 已开启，但当前工作流缺少正反向条件连线，已跳过"
                    }
                }
            }
        }

        // Optional IP-Adapter (supports independent STYLE vs identity/scene/continuity paths)
        if (config.ipAdapter.enabled) {
            val maxIp = config.ipAdapter.maxImages.coerceIn(0, 8)
            val regionalExcludedNames = if (hasRegionalIpImgs) {
                setOfNotNull(
                    request.regionalCharacterAIpImageName?.trim()?.takeIf(String::isNotEmpty),
                    request.regionalCharacterBIpImageName?.trim()?.takeIf(String::isNotEmpty)
                )
            } else emptySet()
            val explicitStyleImages = request.ipAdapterStyleImageNames.map(String::trim).filter(String::isNotEmpty).distinct()
            // 分域 MaskedIPA(2) 生效时剔除已按 attn_mask 绑定区域 A/B 的角色图，避免全局无遮罩混脸抵消隔离效果
            val explicitIdentityImages = request.ipAdapterIdentityImageNames.map(String::trim)
                .filter { it.isNotEmpty() && it !in regionalExcludedNames }
                .distinct()
            val combinedFallback = request.ipAdapterImageNames.map(String::trim)
                .filter { it.isNotEmpty() && it !in regionalExcludedNames }
                .distinct()
            val styleImages = explicitStyleImages.take(maxIp)
            val identityImages = explicitIdentityImages.filterNot { it in styleImages }.take((maxIp - styleImages.size).coerceAtLeast(0))
            val hasSplitInput = config.ipAdapter.splitStyleAndIdentity && (styleImages.isNotEmpty() || identityImages.isNotEmpty())
            val ipImages = if (hasSplitInput) (styleImages + identityImages) else combinedFallback.take(maxIp)
            var sharedIpaLoaderLink: JsonElement? = null
            val existingIpa = nodes[roles.ipAdapterNodeId]
            val ipWeight = config.ipAdapter.weight.finiteCoerceIn(0f, 2f, 0.7f).toDouble()
            val (ipStart, ipEnd) = orderedRange(config.ipAdapter.startAt, config.ipAdapter.endAt, 0f, 1f)
            val combineEmbeds = config.ipAdapter.combineEmbeds.trim().ifBlank { "concat" }
            val embedsScaling = config.ipAdapter.embedsScaling.trim().ifBlank { "V only" }

            fun buildBatchedImageLink(names: List<String>): JsonElement {
                val loadIds = names.map { name ->
                    val imgId = idGen.next()
                    nodes[imgId] = MutableNode("LoadImage", linkedMapOf("image" to JsonPrimitive(name)))
                    imgId
                }
                var imageLink: JsonElement = link(loadIds.first(), 0)
                for (idx in 1 until loadIds.size) {
                    val batchId = idGen.next()
                    nodes[batchId] = MutableNode(
                        "ImageBatch",
                        linkedMapOf("image1" to imageLink, "image2" to link(loadIds[idx], 0))
                    )
                    imageLink = link(batchId, 0)
                }
                return imageLink
            }

            if (ipImages.isEmpty() && !hasRegionalIpImgs) {
                notices += if (config.ipAdapter.maxImages <= 0) {
                    "IP-Adapter 已开启，但参考图上限为 0，已跳过"
                } else {
                    "IP-Adapter 已开启，但当前分格无参考图，已跳过"
                }
            } else if (existingIpa != null) {
                existingIpa.inputs["weight"] = JsonPrimitive(ipWeight)
                if (existingIpa.inputs.containsKey("start_at")) {
                    existingIpa.inputs["start_at"] = JsonPrimitive(ipStart.toDouble())
                }
                if (existingIpa.inputs.containsKey("end_at")) {
                    existingIpa.inputs["end_at"] = JsonPrimitive(ipEnd.toDouble())
                }
                val substitutedIpCount = substitutedTokens.count { it.startsWith("ipadapter_image_") }
                if (substitutedIpCount > 0) {
                    appliedFeatures += "IP-Adapter($substitutedIpCount)"
                } else {
                    val upstreamLoad = findUpstreamLoadImage(nodes, existingIpa.inputs["image"])
                    if (upstreamLoad != null && ipImages.isNotEmpty()) {
                        upstreamLoad.inputs["image"] = JsonPrimitive(ipImages.first())
                        if (ipImages.size > 1) {
                            notices += "自定义 IP-Adapter 模板仅替换首张上游 LoadImage（共传入 ${ipImages.size} 张）"
                        }
                        appliedFeatures += "IP-Adapter(1)"
                    } else if (ipImages.isEmpty()) {
                        notices += "自定义 IP-Adapter 节点无可用全局参考图，已跳过参考图替换"
                    } else {
                        notices += "自定义 IP-Adapter 节点未找到上游 LoadImage，已跳过参考图替换"
                    }
                }
            } else if (substitutedTokens.any { it.startsWith("ipadapter_image_") }) {
                val count = substitutedTokens.count { it.startsWith("ipadapter_image_") }
                appliedFeatures += "IP-Adapter($count)"
            } else if (roles.samplerNodeId.isNotEmpty()) {
                val sampler = nodes[roles.samplerNodeId]
                val incomingModel = sampler?.inputs?.get("model")
                if (incomingModel != null) {
                    val loaderId = idGen.next()
                    nodes[loaderId] = MutableNode(
                        "IPAdapterUnifiedLoader",
                        linkedMapOf(
                            "model" to incomingModel,
                            "preset" to JsonPrimitive(config.ipAdapter.preset.trim().ifBlank { "PLUS (high strength)" })
                        )
                    )
                    var currentModelLink = link(loaderId, 0)
                    val ipadapterLink = link(loaderId, 1)
                    sharedIpaLoaderLink = ipadapterLink
                    if (hasSplitInput) {
                        val parts = mutableListOf<String>()
                        if (styleImages.isNotEmpty()) {
                            val (sStart, sEnd) = orderedRange(config.ipAdapter.styleStartAt, config.ipAdapter.styleEndAt, 0f, 0.85f)
                            val rawStyleWeight = request.styleIpAdapterWeightOverride ?: config.ipAdapter.styleWeight
                            val sWeight = rawStyleWeight.finiteCoerceIn(0f, 2f, 0.65f).toDouble()
                            val sType = config.ipAdapter.styleWeightType.trim().ifBlank { "style transfer" }
                            val styleIpaId = idGen.next()
                            nodes[styleIpaId] = MutableNode(
                                "IPAdapterAdvanced",
                                linkedMapOf(
                                    "model" to currentModelLink,
                                    "ipadapter" to ipadapterLink,
                                    "image" to buildBatchedImageLink(styleImages),
                                    "weight" to JsonPrimitive(sWeight),
                                    "weight_type" to JsonPrimitive(sType),
                                    "combine_embeds" to JsonPrimitive(combineEmbeds),
                                    "start_at" to JsonPrimitive(sStart.toDouble()),
                                    "end_at" to JsonPrimitive(sEnd.toDouble()),
                                    "embeds_scaling" to JsonPrimitive(embedsScaling)
                                )
                            )
                            currentModelLink = link(styleIpaId, 0)
                            parts += "style=${styleImages.size}"
                        }
                        if (identityImages.isNotEmpty()) {
                            val isUndressedShot = request.wardrobeState.trim().uppercase() in setOf(
                                "INNERWEAR_HALF_OFF", "FULLY_UNDRESSED_DRAPED", "FULLY_UNDRESSED"
                            )
                            val isFaceIdPreset = config.ipAdapter.preset.contains("FACEID", ignoreCase = true)
                            val (rawStart, rawEnd) = orderedRange(config.ipAdapter.identityStartAt, config.ipAdapter.identityEndAt, 0f, 1f)
                            val iStart = rawStart
                            val iEnd = when {
                                isUndressedShot && !isFaceIdPreset -> rawEnd.coerceAtMost(0.72f).coerceAtLeast(iStart)
                                isUndressedShot && isFaceIdPreset -> rawEnd.coerceAtMost(0.85f).coerceAtLeast(iStart)
                                else -> rawEnd
                            }
                            val iWeight = config.ipAdapter.identityWeight.finiteCoerceIn(0f, 2f, 0.75f).toDouble()
                            val configuredType = config.ipAdapter.identityWeightType.trim().ifBlank { "linear" }
                            val iType = if (isUndressedShot && !isFaceIdPreset) "ease in-out" else configuredType
                            if (isUndressedShot && !isFaceIdPreset) {
                                notices += "脱卸镜头已自动降低全局 IP-Adapter 服饰泄露（weight_type=ease in-out, end_at=${"%.2f".format(Locale.US, iEnd)}；推荐配合 FaceID 预设）"
                            }
                            val idIpaId = idGen.next()
                            nodes[idIpaId] = MutableNode(
                                "IPAdapterAdvanced",
                                linkedMapOf(
                                    "model" to currentModelLink,
                                    "ipadapter" to ipadapterLink,
                                    "image" to buildBatchedImageLink(identityImages),
                                    "weight" to JsonPrimitive(iWeight),
                                    "weight_type" to JsonPrimitive(iType),
                                    "combine_embeds" to JsonPrimitive(combineEmbeds),
                                    "start_at" to JsonPrimitive(iStart.toDouble()),
                                    "end_at" to JsonPrimitive(iEnd.toDouble()),
                                    "embeds_scaling" to JsonPrimitive(embedsScaling)
                                )
                            )
                            currentModelLink = link(idIpaId, 0)
                            parts += "id=${identityImages.size}"
                        }
                        appliedFeatures += "IP-Adapter(${parts.joinToString(",")})"
                    } else if (ipImages.isNotEmpty()) {
                        val ipaId = idGen.next()
                        nodes[ipaId] = MutableNode(
                            "IPAdapterAdvanced",
                            linkedMapOf(
                                "model" to currentModelLink,
                                "ipadapter" to ipadapterLink,
                                "image" to buildBatchedImageLink(ipImages),
                                "weight" to JsonPrimitive(ipWeight),
                                "weight_type" to JsonPrimitive("linear"),
                                "combine_embeds" to JsonPrimitive(combineEmbeds),
                                "start_at" to JsonPrimitive(ipStart.toDouble()),
                                "end_at" to JsonPrimitive(ipEnd.toDouble()),
                                "embeds_scaling" to JsonPrimitive(embedsScaling)
                            )
                        )
                        currentModelLink = link(ipaId, 0)
                        appliedFeatures += "IP-Adapter(${ipImages.size})"
                    }
                    // Optional per-character masked IP-Adapter (attn_mask prevents face/hair bleed in two-shots)
                    val regMaskA = regionalMaskALink
                    val regMaskB = regionalMaskBLink
                    val regIpaLoader = sharedIpaLoaderLink
                    if (hasRegionalIpImgs && regMaskA != null && regMaskB != null && regIpaLoader != null) {
                        val isUndressedShot = request.wardrobeState.trim().uppercase() in setOf(
                            "INNERWEAR_HALF_OFF", "FULLY_UNDRESSED_DRAPED", "FULLY_UNDRESSED"
                        )
                        val isFaceIdPreset = config.ipAdapter.preset.contains("FACEID", ignoreCase = true)
                        val charW = config.regional.perCharacterIpWeight.finiteCoerceIn(0f, 2f, 0.72f).toDouble()
                        val charWeightType = if (isUndressedShot && !isFaceIdPreset) "ease in-out" else "linear"
                        val charEndAt = when {
                            isUndressedShot && !isFaceIdPreset -> 0.72
                            isUndressedShot && isFaceIdPreset -> 0.85
                            else -> 1.0
                        }
                        if (isUndressedShot && !isFaceIdPreset) {
                            notices += "分域 MaskedIPA(2) 已切换低服饰泄露策略（weight_type=ease in-out, end_at=0.72）"
                        }
                        val charImgAId = idGen.next()
                        val charImgBId = idGen.next()
                        val ipaAId = idGen.next()
                        val ipaBId = idGen.next()
                        nodes[charImgAId] = MutableNode("LoadImage", linkedMapOf("image" to JsonPrimitive(request.regionalCharacterAIpImageName!!.trim())))
                        nodes[charImgBId] = MutableNode("LoadImage", linkedMapOf("image" to JsonPrimitive(request.regionalCharacterBIpImageName!!.trim())))
                        nodes[ipaAId] = MutableNode(
                            "IPAdapterAdvanced",
                            linkedMapOf(
                                "model" to currentModelLink,
                                "ipadapter" to regIpaLoader,
                                "image" to link(charImgAId, 0),
                                "attn_mask" to regMaskA,
                                "weight" to JsonPrimitive(charW),
                                "weight_type" to JsonPrimitive(charWeightType),
                                "combine_embeds" to JsonPrimitive(combineEmbeds),
                                "start_at" to JsonPrimitive(0.0),
                                "end_at" to JsonPrimitive(charEndAt),
                                "embeds_scaling" to JsonPrimitive(embedsScaling)
                            )
                        )
                        nodes[ipaBId] = MutableNode(
                            "IPAdapterAdvanced",
                            linkedMapOf(
                                "model" to link(ipaAId, 0),
                                "ipadapter" to regIpaLoader,
                                "image" to link(charImgBId, 0),
                                "attn_mask" to regMaskB,
                                "weight" to JsonPrimitive(charW),
                                "weight_type" to JsonPrimitive(charWeightType),
                                "combine_embeds" to JsonPrimitive(combineEmbeds),
                                "start_at" to JsonPrimitive(0.0),
                                "end_at" to JsonPrimitive(charEndAt),
                                "embeds_scaling" to JsonPrimitive(embedsScaling)
                            )
                        )
                        currentModelLink = link(ipaBId, 0)
                        appliedFeatures += "MaskedIPA(2)"
                    }
                    sampler.inputs["model"] = currentModelLink
                    if (roles.hiresSamplerNodeId.isNotEmpty()) {
                        nodes[roles.hiresSamplerNodeId]?.let { hs -> hs.inputs["model"] = currentModelLink }
                    }
                } else {
                    notices += "IP-Adapter 已开启，但当前工作流缺少采样器 model 连线，已跳过自动注入"
                }
            } else {
                notices += "IP-Adapter 已开启，但当前工作流未找到采样器节点，已跳过自动注入"
            }
        }

        // Optional Hires Fix
        if (config.hiresFix.enabled) {
            val rawScale = config.hiresFix.scale
            when {
                !rawScale.isFinite() || rawScale <= 1.01f ->
                    notices += "高清修复倍率无效（需大于 1.01），已跳过注入"
                roles.samplerNodeId.isEmpty() ->
                    notices += "当前工作流未找到采样器节点，已跳过高清修复注入"
                else -> {
                    val scale = rawScale.coerceIn(1.1f, 3.0f)
                    val (targetW, targetH) = computeProportionalHiresDimensions(
                        width = width,
                        height = height,
                        scale = scale,
                        alignTo = effectiveAlign
                    )
                    val hiresSteps = config.hiresFix.steps.coerceIn(1, 100)
                    val hiresDenoise = config.hiresFix.denoise.finiteCoerceIn(0.05f, 0.95f, 0.4f).toDouble()
                    val existingHires = nodes[roles.hiresSamplerNodeId]

                    if (existingHires != null) {
                        if (existingHires.inputs.containsKey("seed")) existingHires.inputs["seed"] = JsonPrimitive(effectiveSeed)
                        if (existingHires.inputs.containsKey("noise_seed")) existingHires.inputs["noise_seed"] = JsonPrimitive(effectiveSeed)
                        existingHires.inputs["steps"] = JsonPrimitive(hiresSteps)
                        existingHires.inputs["denoise"] = JsonPrimitive(hiresDenoise)
                        appliedFeatures += "Hires(${"%.2f".format(Locale.US, scale)}x)"
                    } else {
                        val primarySampler = nodes[roles.samplerNodeId]
                        val vaeDecodeEntry = nodes.entries.firstOrNull { (_, n) ->
                            n.classType == "VAEDecode" && isLinkTo(n.inputs["samples"], roles.samplerNodeId, 0)
                        }
                        if (primarySampler == null || vaeDecodeEntry == null) {
                            notices += "当前工作流未找到 VAEDecode，已跳过自动高清修复注入"
                        } else {
                            val samplerModel = primarySampler.inputs["model"]
                                ?: roles.checkpointNodeId.takeIf(String::isNotEmpty)?.let { link(it, 0) }
                            val samplerPos = primarySampler.inputs["positive"]
                                ?: roles.positiveNodeId.takeIf(String::isNotEmpty)?.let { link(it, 0) }
                            val samplerNeg = primarySampler.inputs["negative"]
                                ?: roles.negativeNodeId.takeIf(String::isNotEmpty)?.let { link(it, 0) }
                            val upscaler = config.hiresFix.upscalerModel.trim()
                            val useLatentUpscale = upscaler.isEmpty() || upscaler.startsWith("Latent", ignoreCase = true)
                            val pixelVaeLink = if (useLatentUpscale) null else {
                                vaeDecodeEntry.value.inputs["vae"] ?: resolveVaeLink(nodes, roles.checkpointNodeId)
                            }
                            when {
                                samplerModel == null || samplerPos == null || samplerNeg == null ->
                                    notices += "当前工作流缺少采样器 model/positive/negative 连线，已跳过自动高清修复注入"
                                !useLatentUpscale && pixelVaeLink == null ->
                                    notices += "当前工作流缺少可用的 VAE 节点，已跳过像素放大高清修复注入"
                                else -> {
                                    val hiresLatentLink: JsonElement = if (useLatentUpscale) {
                                        val upId = idGen.next()
                                        nodes[upId] = MutableNode(
                                            "LatentUpscale",
                                            linkedMapOf(
                                                "samples" to link(roles.samplerNodeId, 0),
                                                "upscale_method" to JsonPrimitive(resolveLatentUpscaleMethod(upscaler, config.hiresFix.latentUpscaleMethod)),
                                                "width" to JsonPrimitive(targetW),
                                                "height" to JsonPrimitive(targetH),
                                                "crop" to JsonPrimitive("disabled")
                                            )
                                        )
                                        link(upId, 0)
                                    } else {
                                        val midDecodeId = idGen.next()
                                        val loaderId = idGen.next()
                                        val upImgId = idGen.next()
                                        val scaleImgId = idGen.next()
                                        val reEncodeId = idGen.next()
                                        nodes[midDecodeId] = MutableNode(
                                            "VAEDecode",
                                            linkedMapOf("samples" to link(roles.samplerNodeId, 0), "vae" to pixelVaeLink!!)
                                        )
                                        nodes[loaderId] = MutableNode(
                                            "UpscaleModelLoader",
                                            linkedMapOf("model_name" to JsonPrimitive(upscaler))
                                        )
                                        nodes[upImgId] = MutableNode(
                                            "ImageUpscaleWithModel",
                                            linkedMapOf("upscale_model" to link(loaderId, 0), "image" to link(midDecodeId, 0))
                                        )
                                        nodes[scaleImgId] = MutableNode(
                                            "ImageScale",
                                            linkedMapOf(
                                                "image" to link(upImgId, 0),
                                                "upscale_method" to JsonPrimitive("lanczos"),
                                                "width" to JsonPrimitive(targetW),
                                                "height" to JsonPrimitive(targetH),
                                                "crop" to JsonPrimitive("disabled")
                                            )
                                        )
                                        nodes[reEncodeId] = MutableNode(
                                            "VAEEncode",
                                            linkedMapOf("pixels" to link(scaleImgId, 0), "vae" to pixelVaeLink)
                                        )
                                        link(reEncodeId, 0)
                                    }

                                    val hiresSamplerId = idGen.next()
                                    nodes[hiresSamplerId] = MutableNode(
                                        "KSampler",
                                        linkedMapOf(
                                            "seed" to JsonPrimitive(effectiveSeed),
                                            "steps" to JsonPrimitive(hiresSteps),
                                            "cfg" to (primarySampler.inputs["cfg"] ?: JsonPrimitive(safeCfg)),
                                            "sampler_name" to (primarySampler.inputs["sampler_name"] ?: JsonPrimitive(config.samplerName.ifBlank { "euler_ancestral" })),
                                            "scheduler" to (primarySampler.inputs["scheduler"] ?: JsonPrimitive(config.scheduler.ifBlank { "karras" })),
                                            "denoise" to JsonPrimitive(hiresDenoise),
                                            "model" to samplerModel,
                                            "positive" to samplerPos,
                                            "negative" to samplerNeg,
                                            "latent_image" to hiresLatentLink
                                        )
                                    )
                                    vaeDecodeEntry.value.inputs["samples"] = link(hiresSamplerId, 0)
                                    appliedFeatures += "Hires(${"%.2f".format(Locale.US, scale)}x)"
                                }
                            }
                        }
                    }
                }
            }
        }

        // Optional automatic FaceDetailer / HandDetailer (ComfyUI Impact Pack)
        if (config.detailer.enabled && (config.detailer.faceEnabled || config.detailer.handEnabled)) {
            val saveNode = nodes[roles.saveImageNodeId]
            val primarySampler = nodes[roles.samplerNodeId]
            val modelLink = primarySampler?.inputs?.get("model")
                ?: roles.checkpointNodeId.takeIf(String::isNotEmpty)?.let { link(it, 0) }
            val posLink = primarySampler?.inputs?.get("positive")
                ?: roles.positiveNodeId.takeIf(String::isNotEmpty)?.let { link(it, 0) }
            val negLink = primarySampler?.inputs?.get("negative")
                ?: roles.negativeNodeId.takeIf(String::isNotEmpty)?.let { link(it, 0) }
            val vaeLink = resolveVaeLink(nodes, roles.checkpointNodeId)
            val clipLink = resolveClipLink(nodes, roles.positiveNodeId, roles.checkpointNodeId)
            val initialImgLink = saveNode?.inputs?.get("images")
            if (saveNode == null || initialImgLink == null || modelLink == null || posLink == null ||
                negLink == null || vaeLink == null || clipLink == null
            ) {
                notices += "已开启 FaceDetailer/HandDetailer，但工作流缺少 SaveImage 或 model/clip/vae/conditioning 连线，已跳过"
            } else {
                var currentImgLink: JsonElement = initialImgLink
                val bboxThr = config.detailer.bboxThreshold.finiteCoerceIn(0.1f, 0.95f, 0.5f).toDouble()
                val cropFactor = config.detailer.cropFactor.finiteCoerceIn(1.2f, 4.0f, 2.0f).toDouble()
                val samplerName = config.samplerName.trim().ifBlank { "euler_ancestral" }
                val schedulerName = config.scheduler.trim().ifBlank { "karras" }

                fun attachDetailer(detectorModel: String, denoise: Float, steps: Int, guideSize: Int, label: String) {
                    val detId = idGen.next()
                    val detailerId = idGen.next()
                    nodes[detId] = MutableNode(
                        "UltralyticsDetectorProvider",
                        linkedMapOf("model_name" to JsonPrimitive(detectorModel.trim()))
                    )
                    nodes[detailerId] = MutableNode(
                        "FaceDetailer",
                        linkedMapOf(
                            "image" to currentImgLink,
                            "model" to modelLink,
                            "clip" to clipLink,
                            "vae" to vaeLink,
                            "positive" to posLink,
                            "negative" to negLink,
                            "bbox_detector" to link(detId, 0),
                            "guide_size" to JsonPrimitive(guideSize.coerceIn(256, 1024)),
                            "guide_size_for" to JsonPrimitive(true),
                            "max_size" to JsonPrimitive(1024),
                            "seed" to JsonPrimitive(effectiveSeed),
                            "steps" to JsonPrimitive(steps.coerceIn(5, 60)),
                            "cfg" to JsonPrimitive(safeCfg),
                            "sampler_name" to JsonPrimitive(samplerName),
                            "scheduler" to JsonPrimitive(schedulerName),
                            "denoise" to JsonPrimitive(denoise.finiteCoerceIn(0.1f, 0.8f, 0.35f).toDouble()),
                            "feather" to JsonPrimitive(5),
                            "noise_mask" to JsonPrimitive(true),
                            "force_inpaint" to JsonPrimitive(true),
                            "bbox_threshold" to JsonPrimitive(bboxThr),
                            "bbox_dilation" to JsonPrimitive(10),
                            "bbox_crop_factor" to JsonPrimitive(cropFactor),
                            "sam_detection_hint" to JsonPrimitive("center-1"),
                            "sam_dilation" to JsonPrimitive(0),
                            "sam_threshold" to JsonPrimitive(0.93),
                            "sam_bbox_expansion" to JsonPrimitive(0),
                            "sam_mask_hint_threshold" to JsonPrimitive(0.7),
                            "sam_mask_hint_use_negative" to JsonPrimitive("False"),
                            "drop_size" to JsonPrimitive(10),
                            "wildcard" to JsonPrimitive(""),
                            "cycle" to JsonPrimitive(1)
                        )
                    )
                    currentImgLink = link(detailerId, 0)
                    appliedFeatures += label
                }

                if (config.detailer.faceEnabled && config.detailer.faceDetectorModel.isNotBlank()) {
                    attachDetailer(
                        detectorModel = config.detailer.faceDetectorModel,
                        denoise = config.detailer.faceDenoise,
                        steps = config.detailer.faceSteps,
                        guideSize = config.detailer.faceGuideSize,
                        label = "FaceDetailer"
                    )
                }
                if (config.detailer.handEnabled && config.detailer.handDetectorModel.isNotBlank()) {
                    attachDetailer(
                        detectorModel = config.detailer.handDetectorModel,
                        denoise = config.detailer.handDenoise,
                        steps = config.detailer.handSteps,
                        guideSize = config.detailer.handGuideSize,
                        label = "HandDetailer"
                    )
                }
                saveNode.inputs["images"] = currentImgLink
            }
        }

        if (request.referenceBindingsMeta.isNotBlank() && roles.positiveNodeId.isNotEmpty()) {
            nodes[roles.positiveNodeId]?.meta?.put("reference_bindings", JsonPrimitive(request.referenceBindingsMeta.trim()))
        }
        val finalGraph = buildJsonObject {
            nodes.forEach { (id, node) ->
                put(id, buildJsonObject {
                    put("class_type", node.classType)
                    put("inputs", JsonObject(node.inputs))
                    if (node.meta.isNotEmpty()) {
                        put("_meta", JsonObject(node.meta))
                    }
                })
            }
        }
        return ComfyUiCompiledWorkflow(
            promptGraph = finalGraph,
            clientId = "hg_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            seed = effectiveSeed,
            saveImageNodeId = roles.saveImageNodeId,
            width = width,
            height = height,
            appliedFeatures = appliedFeatures,
            notices = notices
        )
    }

    private data class MutableNode(
        val classType: String,
        val inputs: LinkedHashMap<String, JsonElement>,
        val meta: LinkedHashMap<String, JsonElement> = linkedMapOf()
    )

    private data class SplitRegionSpec(
        val aw: Int, val ah: Int,
        val bx: Int, val by: Int, val bw: Int, val bh: Int,
        val fRight: Int, val fBottom: Int, val fLeft: Int, val fTop: Int
    )

    private data class ResolvedRoles(
        val checkpointNodeId: String = "",
        val positiveNodeId: String = "",
        val negativeNodeId: String = "",
        val samplerNodeId: String = "",
        val hiresSamplerNodeId: String = "",
        val latentNodeId: String = "",
        val saveImageNodeId: String = "",
        val controlNetNodeId: String = "",
        val ipAdapterNodeId: String = ""
    )

    private class NodeIdGenerator(existingKeys: Set<String>) {
        private var counter = (existingKeys.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 10).coerceAtLeast(10) + 1
        private val used = existingKeys.toMutableSet()
        fun next(): String {
            while (!used.add(counter.toString())) counter++
            return counter.toString().also { counter++ }
        }
    }

    private fun toMutableGraph(graph: JsonObject): LinkedHashMap<String, MutableNode> {
        val out = linkedMapOf<String, MutableNode>()
        graph.forEach { (id, value) ->
            val obj = value as? JsonObject ?: throw IllegalArgumentException("节点 #$id 不是 JSON 对象")
            val classType = obj["class_type"]?.stringOrNull()?.trim()?.takeIf(String::isNotEmpty)
                ?: throw IllegalArgumentException("节点 #$id 缺少有效的 class_type")
            val inputs = LinkedHashMap<String, JsonElement>()
            (obj["inputs"] as? JsonObject)?.forEach { (k, v) -> inputs[k] = v }
            val meta = LinkedHashMap<String, JsonElement>()
            (obj["_meta"] as? JsonObject)?.forEach { (k, v) -> meta[k] = v }
            out[id] = MutableNode(classType, inputs, meta)
        }
        return out
    }

    private fun resolveRoles(
        nodes: Map<String, MutableNode>,
        overrides: com.huangguo.drama.domain.model.ComfyUiWorkflowOverrides
    ): ResolvedRoles {
        fun validOrNull(id: String): String? = id.trim().takeIf { it.isNotEmpty() && nodes.containsKey(it) }

        val samplers = nodes.entries.filter { it.value.classType in samplerClasses }
            .sortedBy { it.key.toIntOrNull() ?: Int.MAX_VALUE }
        val samplerId = validOrNull(overrides.samplerNodeId)
            ?: samplers.firstOrNull { (it.value.inputs["denoise"]?.doubleOrNull() ?: 1.0) >= 0.99 }?.key
            ?: samplers.firstOrNull()?.key.orEmpty()
        val hiresId = validOrNull(overrides.hiresSamplerNodeId)
            ?: samplers.firstOrNull { it.key != samplerId }?.key.orEmpty()
        val samplerNode = nodes[samplerId]

        val checkpointId = validOrNull(overrides.checkpointNodeId)
            ?: nodes.entries.firstOrNull { it.value.classType in checkpointClasses }?.key.orEmpty()
        val latentId = validOrNull(overrides.latentNodeId)
            ?: linkedNodeId(samplerNode?.inputs?.get("latent_image"))?.takeIf { nodes[it]?.classType in latentClasses }
            ?: nodes.entries.firstOrNull { it.value.classType in latentClasses }?.key.orEmpty()

        val clipEncodeIds = nodes.entries.filter { it.value.classType.startsWith("CLIPTextEncode") }.map { it.key }
        val positiveId = validOrNull(overrides.positiveNodeId)
            ?: followToClass(nodes, samplerNode?.inputs?.get("positive"), { it.startsWith("CLIPTextEncode") })
            ?: clipEncodeIds.firstOrNull { id ->
                nodes[id]?.inputs?.get("text")?.stringOrNull()?.contains("positive", true) == true
            }
            ?: clipEncodeIds.firstOrNull().orEmpty()
        val negativeId = validOrNull(overrides.negativeNodeId)
            ?: followToClass(nodes, samplerNode?.inputs?.get("negative"), { it.startsWith("CLIPTextEncode") })
            ?: clipEncodeIds.firstOrNull { it != positiveId }.orEmpty()

        val saveId = validOrNull(overrides.saveImageNodeId)
            ?: nodes.entries.firstOrNull { it.value.classType == "SaveImage" }?.key
            ?: nodes.entries.firstOrNull { it.value.classType in saveClasses }?.key.orEmpty()
        val cnId = validOrNull(overrides.controlNetNodeId)
            ?: nodes.entries.firstOrNull { it.value.classType in controlNetApplyClasses }?.key.orEmpty()
        val ipaId = validOrNull(overrides.ipAdapterNodeId)
            ?: nodes.entries.firstOrNull { it.value.classType in ipAdapterClasses }?.key.orEmpty()

        return ResolvedRoles(
            checkpointNodeId = checkpointId,
            positiveNodeId = positiveId,
            negativeNodeId = negativeId,
            samplerNodeId = samplerId,
            hiresSamplerNodeId = hiresId,
            latentNodeId = latentId,
            saveImageNodeId = saveId,
            controlNetNodeId = cnId,
            ipAdapterNodeId = ipaId
        )
    }

    private fun substitutePlaceholders(
        nodes: Map<String, MutableNode>,
        strings: Map<String, String>,
        numbers: Map<String, Number>
    ): Set<String> {
        val replacedTokens = linkedSetOf<String>()
        nodes.values.forEach { node ->
            node.inputs.keys.toList().forEach { key ->
                val value = node.inputs[key] as? JsonPrimitive ?: return@forEach
                if (!value.isString) return@forEach
                val raw = value.content
                val exact = placeholderRegex.matchEntire(raw.trim())
                if (exact != null) {
                    val token = exact.groupValues[1]
                    val num = numbers[token]
                    if (num != null) {
                        node.inputs[key] = JsonPrimitive(num)
                        replacedTokens += token
                        return@forEach
                    }
                    val str = strings[token]
                    if (str != null) {
                        node.inputs[key] = JsonPrimitive(str)
                        replacedTokens += token
                        return@forEach
                    }
                }
                if (raw.contains("{{")) {
                    var matchedInField = false
                    val replaced = placeholderRegex.replace(raw) { match ->
                        val token = match.groupValues[1]
                        val replacement = strings[token] ?: numbers[token]?.toString()
                        if (replacement != null) {
                            replacedTokens += token
                            matchedInField = true
                            replacement
                        } else {
                            match.value
                        }
                    }
                    if (matchedInField) {
                        node.inputs[key] = JsonPrimitive(replaced)
                    }
                }
            }
        }
        return replacedTokens
    }

    private fun resolveClipLink(nodes: Map<String, MutableNode>, positiveNodeId: String, checkpointNodeId: String): JsonElement? {
        nodes[positiveNodeId]?.inputs?.get("clip")?.takeIf {
            val targetId = linkedNodeId(it)
            targetId != null && targetId in nodes
        }?.let { return it }
        if (checkpointNodeId.isEmpty()) return null
        val ckptNode = nodes[checkpointNodeId] ?: return null
        return if (ckptNode.classType == "UNETLoader") null else link(checkpointNodeId, 1)
    }

    private fun resolveVaeLink(nodes: Map<String, MutableNode>, checkpointNodeId: String): JsonElement? {
        val separateVae = nodes.entries.firstOrNull { it.value.classType == "VAELoader" }?.key
        if (separateVae != null) return link(separateVae, 0)
        nodes.values.firstNotNullOfOrNull { node ->
            node.inputs["vae"]?.takeIf {
                val targetId = linkedNodeId(it)
                targetId != null && targetId in nodes
            }
        }?.let { return it }
        if (checkpointNodeId.isEmpty()) return null
        val ckptNode = nodes[checkpointNodeId] ?: return null
        return if (ckptNode.classType == "UNETLoader") null else link(checkpointNodeId, 2)
    }

    private fun findUpstreamLoadImage(nodes: Map<String, MutableNode>, input: JsonElement?, depth: Int = 0): MutableNode? {
        if (depth > 6) return null
        val targetId = linkedNodeId(input) ?: return null
        val target = nodes[targetId] ?: return null
        if (target.classType == "LoadImage") return target
        return listOf("image", "image1", "pixels").firstNotNullOfOrNull { key ->
            findUpstreamLoadImage(nodes, target.inputs[key], depth + 1)
        }
    }

    private fun followToClass(
        nodes: Map<String, MutableNode>,
        input: JsonElement?,
        predicate: (String) -> Boolean,
        depth: Int = 0,
        visited: MutableSet<String> = mutableSetOf()
    ): String? {
        if (depth > 8) return null
        val id = linkedNodeId(input) ?: return null
        if (!visited.add(id)) return null
        val node = nodes[id] ?: return null
        if (predicate(node.classType)) return id
        return node.inputs.values.firstNotNullOfOrNull { child ->
            followToClass(nodes, child, predicate, depth + 1, visited)
        }
    }

    private fun linkedNodeId(element: JsonElement?): String? {
        val arr = element as? JsonArray ?: return null
        if (arr.size < 2) return null
        return (arr[0] as? JsonPrimitive)?.contentOrNull
    }

    private fun isLinkTo(element: JsonElement?, nodeId: String, outputIndex: Int): Boolean {
        val arr = element as? JsonArray ?: return false
        return arr.size == 2 &&
            (arr[0] as? JsonPrimitive)?.contentOrNull == nodeId &&
            (arr[1] as? JsonPrimitive)?.intOrNull == outputIndex
    }

    private fun link(nodeId: String, outputIndex: Int): JsonArray = buildJsonArray {
        add(nodeId)
        add(outputIndex)
    }

    private fun nodeJson(classType: String, inputsBlock: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject {
            put("class_type", classType)
            put("inputs", buildJsonObject(inputsBlock))
        }

    private fun Float.finiteCoerceIn(min: Float, max: Float, fallback: Float): Float =
        if (isFinite()) coerceIn(min, max) else fallback

    private fun Double.finiteCoerceIn(min: Double, max: Double, fallback: Double): Double =
        if (isFinite()) coerceIn(min, max) else fallback

    private fun orderedRange(start: Float, end: Float, defaultStart: Float, defaultEnd: Float): Pair<Float, Float> {
        val s = start.finiteCoerceIn(0f, 1f, defaultStart)
        val e = end.finiteCoerceIn(0f, 1f, defaultEnd)
        return if (s <= e) s to e else e to s
    }

    private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement.doubleOrNull(): Double? = (this as? JsonPrimitive)?.doubleOrNull
}
