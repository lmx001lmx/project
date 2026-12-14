package com.huangguo.drama.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaWorkLifetimeTest {
    @get:Rule val folder = TemporaryFolder()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationStopsTransformerBeforeReleasingTheLastDirectoryLease() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val output = folder.newFile()
            val first = ActiveMediaWork.acquire(folder.root)
            val started = CompletableDeferred<Unit>()
            var stopped = false
            val job = launch {
                ActiveMediaWork.acquire(folder.root).use {
                    awaitTransformer { _, onStop ->
                        onStop(Runnable {
                            assertFalse(ActiveMediaWork.deleteStale(output, 0))
                            stopped = true
                        })
                        started.complete(Unit)
                    }
                }
            }
            started.await()
            first.close()
            first.close()
            job.cancelAndJoin()
            assertTrue(stopped)
            assertTrue(ActiveMediaWork.deleteStale(output, 0))
        } finally {
            Dispatchers.resetMain()
        }
    }
}
