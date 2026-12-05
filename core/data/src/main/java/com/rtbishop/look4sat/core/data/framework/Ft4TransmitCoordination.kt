package com.rtbishop.look4sat.core.data.framework

import com.rtbishop.look4sat.core.domain.ft4.Ft4CatWindow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Shared RX/TX waveform ownership, independent of the radio connection implementation. */
internal class Ft4TransmitCoordination(private val wakeTracking: () -> Unit) {
    private val users = AtomicInteger()
    private class Reservation(val window: Ft4CatWindow)
    private val reservation = AtomicReference<Reservation?>(null)
    val active: Boolean get() = users.get() > 0
    val reservedWindow: Ft4CatWindow? get() = reservation.get()?.window

    fun reserve(window: Ft4CatWindow): AutoCloseable {
        val claim = Reservation(window)
        reservation.set(claim)
        wakeTracking()
        val closed = AtomicBoolean()
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                reservation.compareAndSet(claim, null)
                wakeTracking()
            }
        }
    }

    fun protect(): AutoCloseable {
        users.incrementAndGet()
        wakeTracking()
        val closed = AtomicBoolean()
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                users.decrementAndGet()
                wakeTracking()
            }
        }
    }
}
