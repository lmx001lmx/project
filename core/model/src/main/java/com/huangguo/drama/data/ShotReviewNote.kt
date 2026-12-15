package com.huangguo.drama.data

import kotlinx.serialization.Serializable

/**
 * 导演审片批注问题分类标签。
 */
@Serializable
enum class ReviewIssueTag(val id: String, val label: String) {
    ARTIFACT("artifact", "穿帮"),
    LIP_SYNC("lip_sync", "口型"),
    PACING("pacing", "节奏"),
    OUTFIT("outfit", "服装"),
    COMPOSITION("composition", "构图"),
    DIALOGUE("dialogue", "台词"),
    OTHER("other", "其他");

    companion object {
        fun fromId(id: String?): ReviewIssueTag =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: OTHER
    }
}

/**
 * 单条导演审片批注记录。
 */
@Serializable
data class ShotReviewNote(
    val id: String,
    val shotId: String,
    val episodeId: String,
    val projectId: String,
    val tagId: String = ReviewIssueTag.ARTIFACT.id,
    val comment: String,
    val resolved: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val resolvedAt: Long = 0L,
    val timestampMs: Long = -1L
) {
    val tag: ReviewIssueTag get() = ReviewIssueTag.fromId(tagId)
}
