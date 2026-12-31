package com.huangguo.drama.domain

import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.classifyRemoteError
import com.huangguo.drama.work.BatchGenerationWorker
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteErrorClassifierTest {

    @Test
    fun moderationKeywordsTakePrecedenceOverIllegalArgumentException() {
        val samples = listOf(
            "审核未通过：画面包含敏感元素",
            "请求被拒绝生成，请调整提示词",
            "Request blocked due to inappropriate content",
            "Your prompt was rejected by the safety system",
            "服务商已过滤内容，已停止写入"
        )
        samples.forEach { message ->
            val iae = IllegalArgumentException(message)
            val (category, retryable) = BatchGenerationWorker.classifyWorkerError(iae)
            assertEquals("Expected moderation for: $message", BatchGenerationWorker.ERROR_CATEGORY_MODERATION, category)
            assertFalse("Moderation refusal should not be retryable: $message", retryable)

            val adapterErr = AdapterException(provider = "test", httpCode = 400, message = message)
            val classified = adapterErr.classifyRemoteError()
            assertEquals(RemoteErrorCategory.MODERATION_BLOCKED, classified.category)
            assertTrue(classified.isModerationRefusal)
            assertFalse(classified.retryable)
        }
    }

    @Test
    fun budgetAndCancellationPreserveStrictSemantics() {
        val budget = BudgetExceededException("预算熔断：超出上限").classifyRemoteError()
        assertEquals(RemoteErrorCategory.BUDGET_EXCEEDED, budget.category)
        assertFalse(budget.retryable)
        assertTrue(budget.isBatchFatal)

        val cancelled = CancellationException("cancelled").classifyRemoteError()
        assertTrue(cancelled.isCancelled)
        assertFalse(cancelled.isModerationRefusal)
        assertFalse(cancelled.retryable)
    }

    @Test
    fun allWireKeysMatchBatchGenerationWorkerConstants() {
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_BUDGET, RemoteErrorCategory.BUDGET_EXCEEDED.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_AUTH, RemoteErrorCategory.AUTH_ERROR.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_QUOTA, RemoteErrorCategory.QUOTA_EXCEEDED.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_INVALID_INPUT, RemoteErrorCategory.INVALID_INPUT.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_RATE_LIMIT, RemoteErrorCategory.RATE_LIMIT.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_TIMEOUT, RemoteErrorCategory.TIMEOUT.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_NETWORK, RemoteErrorCategory.NETWORK_ERROR.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_SERVER, RemoteErrorCategory.SERVER_ERROR.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_MODERATION, RemoteErrorCategory.MODERATION_BLOCKED.wireKey)
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_UNKNOWN, RemoteErrorCategory.UNKNOWN_ERROR.wireKey)
    }
}
