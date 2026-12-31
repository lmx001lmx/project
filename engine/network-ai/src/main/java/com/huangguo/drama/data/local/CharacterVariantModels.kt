package com.huangguo.drama.data.local

import kotlinx.serialization.Serializable

/**
 * 角色视觉变体类型：支持换装、伤妆/战损、年龄阶段及自定义多维叠加。
 */
@Serializable
enum class CharacterVariantType(val label: String) {
    COSTUME("换装"),
    INJURY_MAKEUP("伤妆/战损"),
    AGE_STAGE("年龄阶段"),
    CUSTOM("自定义")
}

/**
 * 角色视觉变体侧车记录（按项目隔离存储，零 Room Schema 改动）。
 */
@Serializable
data class CharacterVisualVariant(
    val id: String,
    val projectId: String,
    val characterId: String,
    val variantType: CharacterVariantType = CharacterVariantType.COSTUME,
    val label: String,
    val appearanceDelta: String = "",
    val wardrobeOverride: String = "",
    val startEpisodeIndex: Int = 1,
    val endEpisodeIndex: Int? = null,
    val boundShotIds: Set<String> = emptySet(),
    val localImagePath: String = "",
    val remoteImageUrl: String = "",
    val isActive: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * 单镜头解析后的角色视觉变体合成结果。
 */
data class ResolvedCharacterVariant(
    val characterId: String,
    val activeVariants: List<CharacterVisualVariant>,
    val wardrobeOverride: String,
    val appearanceDelta: String,
    val preferredImagePath: String,
    val preferredImageUrl: String
)
