package com.rtbishop.look4sat.core.domain.repository

/** Station-relative samples from a pinned phone-side orbit solution. */
data class OfflineEphemerisPoint(val azimuthTenths: Int, val elevationTenths: Int, val rangeRateMps: Int)

data class OfflineEphemeris(
    val name: String,
    val profileKey: String,
    val startUtcSeconds: Long,
    val stepMillis: Int,
    val points: List<OfflineEphemerisPoint>,
    val bases: RadioBaseFrequencies,
    val rxCorrectionHz: Long,
    val txCorrectionHz: Long,
    val tuningStepHz: Long,
    val rxMode: String,
    val txMode: String,
    val narrow: Boolean,
    val txCtcssHz: Double?,
    val rxCtcssHz: Double?,
    val losOffsetMillis: Long = (points.size-1L)*stepMillis
) {
    companion object {
        const val HEADER_SIZE = 80
        const val SAMPLE_SIZE = 6
        const val MAX_POINTS = (4096 - HEADER_SIZE) / SAMPLE_SIZE
    }
}
