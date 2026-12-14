package com.rtbishop.look4sat.core.domain.utility

import org.junit.Assert.assertEquals
import org.junit.Test

class FrequencyTrackingPolicyTest {
    @Test fun adjacentLinearStepsDoNotOscillateAtHalfStep() {
        val base = 145_900_000L
        for (delta in 4L..7L) assertEquals(base, FrequencyTrackingPolicy.target(base + delta, base, 10))
        assertEquals(base + 8, FrequencyTrackingPolicy.target(base + 8, base, 10))
        for (delta in 3L..6L) assertEquals(base + 10, FrequencyTrackingPolicy.target(base + delta, base + 10, 10))
        assertEquals(base + 2, FrequencyTrackingPolicy.target(base + 2, base + 10, 10))
    }

    @Test fun handheldFmAndFineTuningKeepTheirDifferentSteps() {
        val base = 145_900_000L
        assertEquals(base, FrequencyTrackingPolicy.target(base + 3_000, base, 5_000))
        assertEquals(base + 3_750, FrequencyTrackingPolicy.target(base + 3_750, base, 5_000))
        assertEquals(base, FrequencyTrackingPolicy.target(base + 14, base, 20))
        assertEquals(base + 15, FrequencyTrackingPolicy.target(base + 15, base, 20))
    }

    @Test fun firstWriteAndOneHertzRadiosKeepExistingPrecision() {
        assertEquals(145_900_001L, FrequencyTrackingPolicy.target(145_900_001, 145_900_000, 1))
        assertEquals(145_900_004L, FrequencyTrackingPolicy.target(145_900_004, null, 10))
    }
}
