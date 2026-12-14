package com.rtbishop.look4sat.core.data.framework

import com.rtbishop.look4sat.core.domain.ft4.Ft4CatWindow
import com.rtbishop.look4sat.core.domain.time.MonotonicTimeSource
import com.rtbishop.look4sat.core.domain.time.SystemDisciplinedClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RadioCommandActorTest {
    @Test fun measureStopAtTransactionBoundaryWithIndependentAndSharedPtt() = runTest {
        val trace = mutableListOf("clock,ptt,replyDelayMs,write,ack,stopRequested,readback,restored,offCommand,offReply,rfStop")
        for (shared in listOf(true, false)) {
            val epoch = java.util.concurrent.atomic.AtomicLong()
            fun queue() = RadioCommandActor(backgroundScope, nanoTime = { testScheduler.currentTime * 1_000_000L },
                pttGeneration = epoch) { _, _ -> }
            val cat = queue()
            val key = if (shared) cat else queue()
            for (reply in listOf(5L, 25L, 80L, 150L, 350L)) {
                val start = testScheduler.currentTime
                fun elapsed() = testScheduler.currentTime - start
                val ack = CompletableDeferred<Long>()
                val transaction = async {
                    cat.execute {
                        val write = elapsed()
                        kotlinx.coroutines.delay(5)
                        ack.complete(elapsed())
                        kotlinx.coroutines.delay(reply)
                        val read = elapsed()
                        kotlinx.coroutines.delay(12)
                        Triple(write, read, elapsed())
                    }
                }
                val accepted = ack.await()
                val request = elapsed()
                val off = key.executePttOff {
                    val command = elapsed()
                    kotlinx.coroutines.delay(7)
                    command to elapsed()
                }
                val (write, read, restored) = transaction.await()
                assertEquals(if (shared) restored else request, off.first)
                assertEquals(if (shared) reply + 19 else 7L, off.second - request)
                trace += listOf("virtual_ms", if (shared) "shared" else "independent", reply, write,
                    accepted, request, read, restored, off.first, off.second, "unmeasured").joinToString(",")
            }
        }
        java.io.File("build/reports/cat/stop-timing.csv").apply {
            checkNotNull(parentFile).mkdirs()
            writeText(trace.joinToString("\n", postfix = "\n"))
        }
    }

    @Test fun independentStopBypassesBusyCatAndInvalidatesQueuedKeying() = runTest {
        val generation = java.util.concurrent.atomic.AtomicLong()
        val cat = RadioCommandActor(backgroundScope, pttGeneration = generation) { _, _ -> }
        val line = RadioCommandActor(backgroundScope, pttGeneration = generation) { _, _ -> }
        val unblock = CompletableDeferred<Unit>()
        val read = async { cat.execute { unblock.await() } }
        var keyed = false
        val on = async { runCatching { cat.executePttOn { keyed = true } } }
        runCurrent()
        assertTrue(line.executePttOff { true })
        assertFalse(read.isCompleted)
        unblock.complete(Unit)
        read.await()
        assertTrue(on.await().isFailure)
        assertFalse(keyed)
    }

    @Test fun queueAndIoShareOneBudgetAndStopPrecedesPendingWrites() = runTest {
        val events = mutableListOf<String>()
        val actor = RadioCommandActor(backgroundScope, nanoTime = { testScheduler.currentTime * 1_000_000L }) { _, _ -> }
        val slow = async { actor.execute { kotlinx.coroutines.delay(80); events += "reply" } }
        runCurrent()
        val stale = async { runCatching { actor.executePttOn { events += "on" } } }
        val next = async { runCatching {
            actor.execute(100) {
                events += "write"
                kotlinx.coroutines.delay(30)
                events += "late"
            }
        } }
        runCurrent()
        val stop = async { actor.executePttOff { events += "off" } }
        slow.await()
        stop.await()
        assertTrue(stale.await().isFailure)
        assertTrue(next.await().exceptionOrNull() is CancellationException)
        assertEquals(100L, testScheduler.currentTime)
        assertEquals(listOf("reply", "off", "write"), events)
        assertEquals(42, actor.execute { 42 })
    }

    @Test fun slowReplyStopsTheNextFrameButAllowsRoleRestoration() = runTest {
        var now = 6_000L
        val clock = SystemDisciplinedClock(object : MonotonicTimeSource {
            override fun elapsedRealtimeNanos() = now * 1_000_000L
            override fun wallClockMillis() = now
        })
        val writes = mutableListOf<Byte>()
        val wire = TimedRadioTransport(object : RadioTransport {
            override val isConnected = true
            override suspend fun connect() = true
            override suspend fun disconnect() = Unit
            override suspend fun readAvailable(maxBytes: Int) = byteArrayOf()
            override suspend fun write(bytes: ByteArray): Boolean {
                writes += bytes.single()
                return true
            }
        })
        withContext(Ft4CatBudget(Ft4CatWindow(7_500L), clock)) {
            assertTrue(wire.write(byteArrayOf(1)))
            now = 8_001L
            assertTrue(runCatching { wire.write(byteArrayOf(2)) }.exceptionOrNull() is Ft4CatWindowExpired)
            withContext(Ft4CatBudget.cleanup) { assertTrue(wire.write(byteArrayOf(3))) }
        }
        assertEquals(listOf<Byte>(1, 3), writes)
    }

    @Test fun commandFailureCanBeHandledWithoutCancellingCallerOrWorker() = runTest {
        val actor = RadioCommandActor(backgroundScope) { _, _ -> }
        val error = runCatching { actor.execute { error("failed configuration") } }.exceptionOrNull()
        assertEquals("failed configuration", error?.message)
        assertEquals(42, actor.execute { 42 })
    }

    @Test fun callerCancellationStopsOperationAndWorkerAcceptsNextCommand() = runTest {
        val actor = RadioCommandActor(backgroundScope) { _, _ -> }
        val started = CompletableDeferred<Unit>()
        var cleaned = false
        val command = async {
            actor.execute {
                started.complete(Unit)
                try { awaitCancellation() } finally { cleaned = true }
            }
        }
        started.await()
        command.cancel()
        runCurrent()
        assertTrue(cleaned)
        assertEquals(7, actor.execute { 7 })
    }

    @Test fun timeoutDoesNotPreventEmergencyStopFromRunning() = runTest {
        val actor = RadioCommandActor(backgroundScope) { _, _ -> }
        val error = runCatching { actor.execute(timeoutMillis = 20) { awaitCancellation() } }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertTrue(actor.executePttOff { true })
    }
}
