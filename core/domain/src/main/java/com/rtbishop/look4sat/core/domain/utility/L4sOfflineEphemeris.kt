/*
 * Look4Sat. Amateur radio satellite tracker and pass predictor.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.rtbishop.look4sat.core.domain.utility

import com.rtbishop.look4sat.core.domain.predict.OrbitalPos
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.roundToInt

/** L4E2 portable image; the radio writes the commit word only after verification. */
object L4sOfflineEphemeris {
    const val BANK_SIZE = 65536
    // Chosen from the real ISS trajectory error budget; the wire format still supports other steps.
    const val TRACKING_INTERVAL_MS = 1000
    const val BANK_HEADER = 256
    const val PASS_HEADER = 80
    const val VELOCITY = 1
    const val OFFSETS = 2
    const val COMMIT_OFFSET = 56
    private const val MAGIC = 0x3245344c
    private const val COMMITTED = 0x54494d43

    data class Station(val latitudeE7: Int, val longitudeE7: Int, val altitudeM: Int)

    data class RadioConfig(
        val rxMode: Int = 0, val txMode: Int = 0, val narrow: Int = 0,
        val stepHz: Int = 100, val txToneTenths: Int = 0, val rxToneTenths: Int = 0,
        val rxCorrectionHz: Int = 0, val txCorrectionHz: Int = 0
    ) {
        init {
            require(rxMode in 0..3 && txMode in listOf(0, 3) && narrow in 0..2)
            require(stepHz in 10..10000 && stepHz % 10 == 0)
            require(txToneTenths in 0..65535 && rxToneTenths in 0..65535)
            require(rxCorrectionHz in -100000..100000 && txCorrectionHz in -100000..100000)
        }
    }

    data class Pass(
        val norad: Int,
        val startMs: Long,
        val endMs: Long,
        val rxBaseHz: Long,
        val txBaseHz: Long,
        val profileKey: ByteArray,
        val name: String,
        val radio: RadioConfig = RadioConfig(),
        val positionAt: (Long) -> OrbitalPos
    )

    /**
     * Reference frequencies are in the satellite frame, after operator
     * calibration/transponder offset, BEFORE Doppler and radio IF correction.
     * RadioConfig keeps the latter separate so firmware applies it exactly once.
     */
    fun calibratedReference(
        handset: com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies?,
        calculator: com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies?,
        live: com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies?,
        saved: com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies?,
        displayed: com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies?,
        profile: com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies?,
        defaults: com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies,
        receiveOnly: Boolean
    ): com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies {
        val reference=handset ?: calculator ?: live ?: saved ?: profile ?: displayed ?: defaults
        val result=if(receiveOnly) reference.copy(txHz=null) else reference
        require(result.rxHz in 18000000L..1300000000L &&
            (result.txHz==null || result.txHz in 18000000L..1300000000L)) {"Calibrated reference outside L4S frequency range"}
        return result
    }

    fun encode(
        generation: Long,
        createdMs: Long,
        validUntilMs: Long,
        station: Station,
        passes: List<Pass>,
        intervalMs: Int = 5000,
        encoding: Int = VELOCITY
    ): ByteArray {
        require(generation in 0..0xffffffffL && createdMs >= 0 && validUntilMs > createdMs)
        require(station.latitudeE7 in -900000000..900000000)
        require(station.longitudeE7 in -1800000000..1800000000)
        require(intervalMs in 1..60000 && passes.size <= 65535)
        val pointSize = when (encoding) {
            VELOCITY -> 6
            OFFSETS -> 8
            else -> error("Unknown L4E2 encoding")
        }
        val bank = ByteBuffer.allocate(BANK_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        bank.position(BANK_HEADER)
        for (pass in passes) {
            require(pass.startMs >= 0 && pass.endMs > pass.startMs && pass.endMs <= validUntilMs)
            val duration = pass.endMs - pass.startMs
            require(duration <= 0xffffffffL)
            val count = (duration + intervalMs - 1) / intervalMs + 1
            require(count in 2..65535 && count * pointSize + PASS_HEADER <= bank.remaining())
            require((count - 1) * intervalMs <= validUntilMs - pass.startMs)
            require(pass.norad > 0 && pass.profileKey.size == 16)
            require(pass.rxBaseHz in 18000000..1300000000 && (pass.txBaseHz == 0L || pass.txBaseHz in 18000000..1300000000))
            require(pass.name.all { it.code in 32..126 })
            bank.putInt(pass.norad).putLong(pass.startMs)
            bank.putShort(count.toShort()).putShort(intervalMs.toShort())
            bank.put(encoding.toByte()).put(0).put(0).put(0)
            bank.putInt(pass.rxBaseHz.toInt()).putInt(pass.txBaseHz.toInt())
            bank.put(pass.profileKey)
            bank.put(pass.name.toByteArray(Charsets.US_ASCII).copyOf(16))
            bank.putInt(duration.toInt())
            val radio = pass.radio
            bank.put((radio.rxMode or (radio.narrow shl 2)).toByte()).put(radio.txMode.toByte())
            bank.putShort(radio.stepHz.toShort()).putShort(radio.txToneTenths.toShort()).putShort(radio.rxToneTenths.toShort())
            bank.putInt(radio.rxCorrectionHz).putInt(radio.txCorrectionHz)
            repeat(count.toInt()) { index ->
                val time = pass.startMs + index.toLong() * intervalMs
                val position = pass.positionAt(time)
                require(position.orbitValidUntilMillis?.let { time <= it } != false)
                putPoint(bank, position, pass, encoding)
            }
        }
        val used = bank.position()
        bank.position(0)
        bank.putInt(MAGIC).putShort(2).putShort(BANK_HEADER.toShort())
        bank.putInt(used).putInt(generation.toInt())
        bank.putShort(passes.size.toShort()).putShort(0)
        bank.putInt(crc(bank.array(), BANK_HEADER, used - BANK_HEADER))
        bank.putLong(createdMs).putLong(validUntilMs)
        bank.putInt(station.latitudeE7).putInt(station.longitudeE7).putInt(station.altitudeM)
        bank.putInt(crc(bank.array(), 0, 52)).putInt(COMMITTED)
        return bank.array().copyOf(used)
    }

    private fun putPoint(bank: ByteBuffer, position: OrbitalPos, pass: Pass, encoding: Int) {
        require(position.distanceRate.isFinite() && position.azimuth.isFinite() && position.elevation.isFinite())
        if (encoding == VELOCITY) {
            bank.putShort(signed16((position.distanceRate * 2000).roundToInt()))
        } else {
            val rx = (position.getDownlinkFreq(pass.rxBaseHz) - pass.rxBaseHz)
            val tx = if (pass.txBaseHz == 0L) 0L else position.getUplinkFreq(pass.txBaseHz) - pass.txBaseHz
            require(rx in -32768..32767 && tx in -32768..32767)
            bank.putShort(rx.toShort()).putShort(tx.toShort())
        }
        val az = Math.floorMod((Math.toDegrees(position.azimuth) * 10).roundToInt(), 3600)
        val el = (Math.toDegrees(position.elevation) * 10).roundToInt()
        require(el in -900..900)
        bank.putShort(az.toShort()).putShort(el.toShort())
    }

    private fun signed16(value: Int): Short {
        require(value in -32768..32767)
        return value.toShort()
    }

    private fun crc(bytes: ByteArray, offset: Int, length: Int): Int =
        CRC32().apply { update(bytes, offset, length) }.value.toInt()
}
