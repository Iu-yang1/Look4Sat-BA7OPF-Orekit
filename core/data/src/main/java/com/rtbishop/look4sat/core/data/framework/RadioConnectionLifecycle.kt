package com.rtbishop.look4sat.core.data.framework

import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicBoolean

/** Configuration changes, connection and cleanup share one cancellation-safe boundary. */
internal class RadioConnectionLifecycle {
    private val mutex = Mutex()
    private val connecting = AtomicBoolean()

    suspend fun <T> withLock(block: suspend () -> T): T {
        mutex.lock()
        return try { block() } finally { mutex.unlock() }
    }

    suspend fun connect(onDuplicate: () -> Unit, block: suspend () -> Unit) {
        if (!connecting.compareAndSet(false, true)) {
            onDuplicate()
            return
        }
        try {
            withLock(block)
        } finally {
            connecting.set(false)
        }
    }
}
