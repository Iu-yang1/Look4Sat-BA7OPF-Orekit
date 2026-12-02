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
        assertEquals(348, bytes.size)
        assertEquals(0x3245344c, b.getInt(0))
        assertEquals(0x54494d43, b.getInt(56))
        assertEquals(CRC32().apply { update(bytes, 256, 92) }.value.toInt(), b.getInt(20))
        assertEquals(CRC32().apply { update(bytes, 0, 52) }.value.toInt(), b.getInt(52))
        assertEquals(27607, b.getInt(256))
        assertEquals(start, b.getLong(260))
        assertEquals(2, b.getShort(268).toInt())
        assertEquals(5000, b.getShort(270).toInt())
        assertEquals(2, b.getShort(4).toInt())
        assertEquals(100, b.getShort(322).toInt())
        assertEquals(-2000, b.getShort(336).toInt())
        assertEquals(3590, b.getShort(338).toInt())
        assertEquals(2000, b.getShort(342).toInt())
    }

    @Test
    fun eachPassCarriesCalibratedReferenceAndSeparateCorrections() {
        val calibrated=pass().copy(rxBaseHz=436797340,txBaseHz=145849180,
            radio=Eph.RadioConfig(rxCorrectionHz=-120,txCorrectionHz=70))
        val bytes=Eph.encode(7,start,start+20000,station,listOf(calibrated,
            calibrated.copy(startMs=start+10000,endMs=start+15000)))
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for(header in listOf(256,348)) {
            assertEquals(436797340,b.getInt(header+20))
            assertEquals(145849180,b.getInt(header+24))
            assertEquals(-120,b.getInt(header+72))
            assertEquals(70,b.getInt(header+76))
        }
        val rxOnly=Eph.encode(8,start,start+10000,station,listOf(calibrated.copy(txBaseHz=0,
            radio=calibrated.radio.copy(txCorrectionHz=0))))
        assertEquals(0,ByteBuffer.wrap(rxOnly).order(ByteOrder.LITTLE_ENDIAN).getInt(256+24))
    }

    @Test
    fun offsetEncodingAndEndpointCoverage() {
        val bytes = Eph.encode(7, start, start + 15000, station, listOf(pass(start + 7000)),
            encoding = Eph.OFFSETS)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(360, bytes.size)
        assertEquals(3, b.getShort(268).toInt())
        assertEquals(7000, b.getInt(316))
        assertTrue(b.getShort(336) > 0)
        assertTrue(b.getShort(338) < 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectSampleBeyondValidity() {
        Eph.encode(7, start, start + 7000, station, listOf(pass(start + 7000)))
    }
}
