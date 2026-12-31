package com.huangguo.drama.data

/**
 * 跨集服化道与状态连续性台账分类。
 */
enum class ContinuityCategory(
    val displayName: String,
    val promptLabel: String
) {
    COSTUME("服装", "Costume"),
    INJURY_MAKEUP("伤妆", "Injury/Makeup"),
    PROP("道具", "Prop"),
    WEATHER_TIME("天气时间", "Weather/Time"),
    LOCATION_STATE("场景状态", "Location State"),
    AGE_STAGE("年龄阶段", "Age/Stage");

    companion object {
        fun fromName(raw: String?): ContinuityCategory =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: COSTUME
    }
}

enum class ContinuityOrigin { MANUAL, AUTO, LEGACY }

/**
 * 单条跨集连续性状态台账记录。
 */
data class ContinuityEntry(
    val id: String,
    val projectId: String,
    val category: ContinuityCategory,
    val subjectName: String,
    val description: String,
    val startEpisodeIndex: Int,
    val endEpisodeIndex: Int? = null,
    val isActive: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val origin: ContinuityOrigin = ContinuityOrigin.MANUAL
)

/**
 * 跨集连续性冲突或配置异常预警。
 */
data class ContinuityWarning(
    val severity: String,
    val title: String,
    val detail: String,
    val episodeIndex: Int,
    val entryId: String? = null,
    val category: ContinuityCategory? = null,
    val subjectName: String? = null
)
