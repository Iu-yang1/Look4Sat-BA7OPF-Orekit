package com.rtbishop.look4sat.core.domain.utility

import kotlin.math.abs

object FrequencyTrackingPolicy {
    fun target(requestedHz: Long, confirmedHz: Long?, resolutionHz: Long): Long {
        require(resolutionHz > 0)
        if (confirmedHz == null || requestedHz <= 0 || confirmedHz <= 0) return requestedHz
        val threshold = resolutionHz - resolutionHz / 4
        return if (abs(requestedHz - confirmedHz) < threshold) confirmedHz else requestedHz
    }
}
