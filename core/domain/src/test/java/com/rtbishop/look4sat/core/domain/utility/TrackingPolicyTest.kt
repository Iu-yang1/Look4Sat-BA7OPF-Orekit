package com.rtbishop.look4sat.core.domain.utility

import com.rtbishop.look4sat.core.domain.model.RadioControlSettings
import org.junit.Assert.*
import org.junit.Test

class TrackingPolicyTest {
    private val model = RadioControlSettings.MODEL_ICOM_IC705

    @Test fun serviceAndCarrierAreSeparate() {
        for ((name, mode) in mapOf("SSTV" to "FM", "fm sstv" to "FM", "SSTV / PD120" to "FM",
            "SSTV (Robot 36)" to "FM", "USB SSTV" to "USB", "APRS 1200 AFSK" to "FM",
            "AX.25 1200" to "FM", "AFSK1200" to "FM", "9k6 GMSK" to "DATA-FM",
            "9600bps FSK" to "DATA-FM", "USB DATA" to "USB-D", "DATA-USB" to "USB-D",
            "FT4" to "USB-D", "JTTY" to "USB-D", "D-STAR" to "DV", "FM-N" to "NFM")) {
            assertEquals(name, mode, TrackingPolicy.resolve(name, model, 25544))
        }
        for (raw in listOf("LoRa","SSTV","PSK","FSK","Unknown","SSTV SSB"))
            assertNull(TrackingPolicy.resolve(raw, model, 123))
        assertEquals("LSB", TrackingPolicy.resolve("SSTV", model, 123, "LSB image"))
    }

    @Test fun dopplerIsAllowedButInvalidTargetsAreNotClamped() {
        for (rate in listOf(-7.2, 0.0, 7.2))
            assertTrue(TrackingPolicy.accepts(model, RadioFrequencyPlan(rate).downlink(437550000), true))
        assertTrue(TrackingPolicy.accepts(model, 470000000, true))
        assertFalse(TrackingPolicy.accepts(model, 470000001, true))
        assertFalse(TrackingPolicy.accepts(model, 450000001, false))
        assertFalse(TrackingPolicy.accepts(model, 437550001, true, 430000000L..437550000L))
        assertTrue(TrackingPolicy.accepts(model, 437550000, true, 430000000L..437550000L))
    }
}
