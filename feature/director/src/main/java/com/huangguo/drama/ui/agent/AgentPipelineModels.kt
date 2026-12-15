package com.huangguo.drama.ui.agent

import com.huangguo.drama.agent.ToolCallStatus

internal const val MAX_DISCRETE_SLOTS = 24
internal const val IDLE_PLACEHOLDER_SLOTS = 8

internal enum class PipelineStageStatus {
    DONE,
    RUNNING,
    WAITING_APPROVAL,
    FAILED,
    PENDING
}

internal data class PipelineStageItem(
    val stepIndex: Int,
    val title: String,
    val detail: String,
    val status: PipelineStageStatus
)

internal data class ToolStatusSummary(
    val total: Int,
    val succeeded: Int,
    val running: Int,
    val waitingApproval: Int,
    val failed: Int,
    val pending: Int,
    val orderedSlots: List<ToolCallStatus>
)
