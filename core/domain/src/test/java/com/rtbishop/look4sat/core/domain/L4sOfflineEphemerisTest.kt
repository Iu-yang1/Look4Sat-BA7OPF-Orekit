package com.rtbishop.look4sat.core.domain

import com.rtbishop.look4sat.core.domain.predict.OrbitalPos
import com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris as Eph
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class L4sOfflineEphemerisTest {
    private val start = 1800000000000L
    private val station = Eph.Station(280000000, 1150000000, 50)
    private fun pass(end: Long = start + 5000) = Eph.Pass(
        27607, start, end, 436795000, 145850000, ByteArray(16) { it.toByte() }, "SO-50"
    ) { time ->
        val first = time == start
        OrbitalPos(
            azimuth = Math.toRadians(if (first) 359.0 else 1.0),
            elevation = Math.toRadians(if (first) 10.0 else 20.0),
            distanceRate = if (first) -1.0 else 1.0
        )
    }

    @Test
    fun velocityImageMatchesWireContract() {
        val bytes = Eph.encode(7, start, start + 10000, station, listOf(pass()))
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(332, bytes.size)
        assertEquals(0x3145344c, b.getInt(0))
        assertEquals(0x54494d43, b.getInt(56))
        assertEquals(CRC32().apply { update(bytes, 256, 76) }.value.toInt(), b.getInt(20))
        assertEquals(CRC32().apply { update(bytes, 0, 52) }.value.toInt(), b.getInt(52))
        assertEquals(27607, b.getInt(256))
        assertEquals(start, b.getLong(260))
        assertEquals(2, b.getShort(268).toInt())
        assertEquals(5000, b.getShort(270).toInt())
        assertEquals(-2000, b.getShort(320).toInt())
        assertEquals(3590, b.getShort(322).toInt())
        assertEquals(2000, b.getShort(326).toInt())
    }

    @Test
    fun offsetEncodingAndEndpointCoverage() {
        val bytes = Eph.encode(7, start, start + 15000, station, listOf(pass(start + 7000)),
            encoding = Eph.OFFSETS)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(344, bytes.size)
        assertEquals(3, b.getShort(268).toInt())
        assertEquals(7000, b.getInt(316))
        assertTrue(b.getShort(320) > 0)
        assertTrue(b.getShort(322) < 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectSampleBeyondValidity() {
        Eph.encode(7, start, start + 7000, station, listOf(pass(start + 7000)))
    }
}
