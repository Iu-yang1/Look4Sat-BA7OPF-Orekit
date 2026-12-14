package com.rtbishop.look4sat.core.domain.utility

import com.rtbishop.look4sat.core.domain.model.RadioControlSettings
import com.rtbishop.look4sat.core.domain.repository.RadioTuning
import com.rtbishop.look4sat.core.domain.repository.TuningEvidence
import org.junit.Assert.*
import org.junit.Test

class RadioFrequencyPlanTest {
    @Test fun fixedVectorsKeepOriginalSignAndTruncation() {
        for ((rate, tx, rx) in listOf(
            Triple(-7.2, 145896495L, 435110449L),
            Triple(0.0, 145900000L, 435100000L),
            Triple(7.2, 145903504L, 435089550L)
        )) {
            val plan = RadioFrequencyPlan(rate)
            assertEquals(RadioFrequencyPlan.GroundTargets(tx, rx), plan.targets(145900000, 435100000))
            assertEquals(RadioFrequencyPlan.GroundTargets(null, rx), plan.targets(null, 435100000))
            val pair = CalculatorFrequencyPair(145900007L, 435100013L, 145900000L, 435100000L)
            assertEquals(RadioFrequencyPlan.GroundTargets(pair.txHz, pair.rxHz),
                plan.targets(pair.nominalTxHz, pair.nominalRxHz, pair))
        }
    }

    @Test fun noUniversalToleranceOrSyntheticReadbacks() {
        val model = RadioControlSettings.MODEL_ICOM_IC820
        assertEquals(TuningEvidence.ACK_ONLY, RadioTuning.evaluate(model, 145900000, null, true).evidence)
        assertEquals(TuningEvidence.PARTIAL, RadioTuning.evaluate(model, 145900000, 145900001, true).evidence)
        assertEquals(TuningEvidence.PARTIAL, RadioTuning.evaluate(model, 145900000, 145900000, false).evidence)
        assertEquals(TuningEvidence.UNKNOWN, RadioTuning.evaluate(model, 145900000, null, false).evidence)
        assertTrue(RadioTuning.evaluate(model, 145900000, 145900000, true).confirmed)
    }
}
