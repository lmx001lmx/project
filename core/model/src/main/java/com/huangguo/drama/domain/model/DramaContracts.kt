package com.huangguo.drama.domain.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonBuilder

/**
 * 导演/提示词预设统一契约。
 * 供 core/model、core/comic 与 engine 中的枚举共同实现，保留原有属性兼容性。
 */
interface PromptDirectiveSpec {
    val label: String
    val promptDirective: String
    val hasDirective: Boolean
        get() = promptDirective.isNotBlank()
}

/**
 * 画幅比例统一契约。
 * 统一 ComicAspectRatio (ratio, width, height) 与 ComicPanelAspect (ratioLabel, widthRatio, heightRatio)。
 */
interface AspectSpec {
    val ratioLabel: String
    val widthRatio: Float
    val heightRatio: Float
    val aspectRatio: Float
        get() = if (heightRatio > 0f) widthRatio / heightRatio else 1f
}

/**
 * 项目统一的容错 JSON 实例工厂。
 * 开启 ignoreUnknownKeys、coerceInputValues 与 isLenient，适配历史配置与 LLM 非严格输出。
 */
fun createDramaJson(
    prettyPrint: Boolean = false,
    encodeDefaults: Boolean = false,
    configure: JsonBuilder.() -> Unit = {}
): Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
    this.prettyPrint = prettyPrint
    this.encodeDefaults = encodeDefaults
    configure()
}
