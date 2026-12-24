package com.huangguo.drama.data.local

import kotlinx.serialization.Serializable

/**
 * 兼容旧版加密配置和备份。生成与费用统计均忽略这些上限和阈值。
 */
@Serializable
data class CostGovernanceConfig(
    val monthlyBudgetCapCny: Double = 0.0,
    val projectBudgetCapCny: Double = 0.0,
    val warningThresholdPercent: Int = DEFAULT_WARNING_THRESHOLD_PERCENT,
    val hardStopEnabled: Boolean = false
) {
    fun sanitized(): CostGovernanceConfig = copy(
        monthlyBudgetCapCny = if (!monthlyBudgetCapCny.isFinite() || monthlyBudgetCapCny < 0.0) 0.0 else monthlyBudgetCapCny,
        projectBudgetCapCny = if (!projectBudgetCapCny.isFinite() || projectBudgetCapCny < 0.0) 0.0 else projectBudgetCapCny,
        warningThresholdPercent = warningThresholdPercent.coerceIn(MIN_WARNING_THRESHOLD_PERCENT, MAX_WARNING_THRESHOLD_PERCENT)
    )

    companion object {
        const val MIN_WARNING_THRESHOLD_PERCENT = 10
        const val MAX_WARNING_THRESHOLD_PERCENT = 100
        const val DEFAULT_WARNING_THRESHOLD_PERCENT = 80
    }
}
