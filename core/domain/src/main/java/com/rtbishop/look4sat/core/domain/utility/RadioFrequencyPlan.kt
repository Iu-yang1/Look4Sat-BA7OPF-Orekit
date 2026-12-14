package com.rtbishop.look4sat.core.domain.utility

import com.rtbishop.look4sat.core.domain.predict.SPEED_OF_LIGHT

/** Nominal Hz already include reference offsets. Calculator outputs are ground Hz. */
@JvmInline
value class RadioFrequencyPlan(private val rateKmPerSecond: Double) {
    fun uplink(hz: Long) = (hz.toDouble() * (SPEED_OF_LIGHT + rateKmPerSecond * 1000.0) / SPEED_OF_LIGHT).toLong()
    fun downlink(hz: Long) = (hz.toDouble() * (SPEED_OF_LIGHT - rateKmPerSecond * 1000.0) / SPEED_OF_LIGHT).toLong()
    fun targets(txBase: Long?, rxBase: Long?, calculator: CalculatorFrequencyPair? = null) =
        GroundTargets(calculator?.txHz ?: txBase?.let(::uplink), calculator?.rxHz ?: rxBase?.let(::downlink))

    data class GroundTargets(val txHz: Long?, val rxHz: Long?)
}
