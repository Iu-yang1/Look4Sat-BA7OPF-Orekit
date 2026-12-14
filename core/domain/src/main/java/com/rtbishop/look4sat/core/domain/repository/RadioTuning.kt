package com.rtbishop.look4sat.core.domain.repository

import com.rtbishop.look4sat.core.domain.model.RadioControlSettings

enum class TuningEvidence { CONFIRMED, ACK_ONLY, HELD, PARTIAL, UNKNOWN }

/** A requested or quantized frequency is never itself a measurement. */
data class RadioTuning(
    val targetHz: Long,
    val observedHz: Long?,
    val evidence: TuningEvidence
) {
    val confirmed get() = evidence == TuningEvidence.CONFIRMED

    companion object {
        fun evaluate(model: String, targetHz: Long, observedHz: Long?, acknowledged: Boolean): RadioTuning {
            // Retain the IC-705 compatibility allowance. Other drivers supply their own quantized target.
            val tolerance = if (model == RadioControlSettings.MODEL_ICOM_IC705) 10L else 0L
            val observed = observedHz?.takeIf { it > 0 }
            val evidence = when {
                targetHz <= 0L -> TuningEvidence.UNKNOWN
                !acknowledged && observed != null -> TuningEvidence.PARTIAL
                !acknowledged -> TuningEvidence.UNKNOWN
                observed == null -> TuningEvidence.ACK_ONLY
                kotlin.math.abs(observed - targetHz) <= tolerance -> TuningEvidence.CONFIRMED
                else -> TuningEvidence.PARTIAL
            }
            return RadioTuning(targetHz, observed, evidence)
        }
    }
}
