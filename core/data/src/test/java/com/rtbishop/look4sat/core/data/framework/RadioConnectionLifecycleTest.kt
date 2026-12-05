package com.rtbishop.look4sat.core.data.framework

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RadioConnectionLifecycleTest {
    @Test fun duplicateConnectDoesNotRunAndCancellationAllowsRetry() = runTest {
        val lifecycle = RadioConnectionLifecycle()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var duplicates = 0
        val first = launch { lifecycle.connect({ duplicates++ }) { entered.complete(Unit); release.await() } }
        entered.await()
        lifecycle.connect({ duplicates++ }) { error("A second connect must not run") }
        assertEquals(1, duplicates)
        first.cancelAndJoin()
        var retried = false
        lifecycle.connect({ error("Stale connection guard") }) { retried = true }
        assertTrue(retried)
    }

    @Test fun cleanupWaitsForConnectAndExceptionReleasesLock() = runTest {
        val lifecycle = RadioConnectionLifecycle()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val connecting = launch {
            lifecycle.connect({ error("Unexpected duplicate") }) {
                entered.complete(Unit)
                release.await()
                order += "connected"
            }
        }
        entered.await()
        val cleanup = launch { lifecycle.withLock { order += "disconnected" } }
        runCurrent()
        assertTrue(order.isEmpty())
        release.complete(Unit)
        connecting.join()
        cleanup.join()
        assertEquals(listOf("connected", "disconnected"), order)
        runCatching { lifecycle.withLock { error("Failure") } }
        lifecycle.withLock { order += "recovered" }
        assertEquals("recovered", order.last())
    }
}
