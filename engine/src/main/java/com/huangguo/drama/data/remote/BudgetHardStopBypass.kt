package com.huangguo.drama.data.remote

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 一次性预算审批放行标记。
 *
 * 该标记只存在于当前协程上下文（含其子协程）中：
 * - 不会改写共享且持久化的 `CostGovernanceConfig.hardStopEnabled`；
 * - 不会影响其他项目、后台 Worker 或并发的 Agent 会话；
 * - 进程被杀后不会把“硬停已关闭”留在磁盘上。
 *
 * 用法：`withContext(BudgetHardStopBypass()) { /* 用户刚批准的一次超预算操作 */ }`。
 */
class BudgetHardStopBypass : AbstractCoroutineContextElement(BudgetHardStopBypass) {
    companion object Key : CoroutineContext.Key<BudgetHardStopBypass>
}

/** 当前协程是否处于用户一次性批准的预算放行窗口内。 */
suspend fun isBudgetHardStopBypassed(): Boolean =
    currentCoroutineContext()[BudgetHardStopBypass] != null
