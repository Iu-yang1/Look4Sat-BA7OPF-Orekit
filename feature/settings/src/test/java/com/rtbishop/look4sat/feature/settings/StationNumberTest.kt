package com.rtbishop.look4sat.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StationNumberTest {
    @Test fun signedDecimalInput() {
        assertEquals(-12.5, stationNumber(" −12,5 "))
        assertEquals(0.0, stationNumber("0"))
        assertEquals(123.4, stationNumber("+123.4"))
        assertEquals(0.0001, stationNumber("1.0E-4"))
    }

    @Test fun invalidInputDoesNotBecomeZero() {
        for (input in listOf("", " ", "-", ".", "NaN", "Infinity", "3m", "1,2.3", "1e400")) {
            assertNull(input, stationNumber(input))
        }
    }
}
