package com.rtbishop.look4sat.core.data.framework

import com.rtbishop.look4sat.core.domain.ft4.Ft4CatWindow
import org.junit.Assert.*
import org.junit.Test

class Ft4TransmitCoordinationTest {
    @Test fun rxAndTxProtectionsRemainUntilBothClose() {
        var wakes = 0
        val coordination = Ft4TransmitCoordination { wakes++ }
        val rx = coordination.protect()
        val tx = coordination.protect()
        rx.close()
        rx.close()
        assertTrue(coordination.active)
        tx.close()
        tx.close()
        assertFalse(coordination.active)
        assertEquals(4, wakes)
    }

    @Test fun staleReservationCannotClearNewOwnerOfSameWindow() {
        val coordination = Ft4TransmitCoordination {}
        val window = Ft4CatWindow(7_500)
        val old = coordination.reserve(window)
        val current = coordination.reserve(window)
        old.close()
        assertEquals(window, coordination.reservedWindow)
        current.close()
        assertNull(coordination.reservedWindow)
    }
}
