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

    @Test
    fun calibratedReferenceIsSerializedInEveryPassWithoutFoldingInRadioCorrection() {
        val defaults=com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(436795000,145850000)
        val saved=defaults.copy(rxHz=436795250,txHz=145849750)
        val handset=saved.copy(rxHz=436795370,txHz=145849630)
        val reference=Eph.calibratedReference(handset,null,null,saved,null,defaults,defaults,false)
        assertEquals(handset,reference)
        assertEquals(saved,Eph.calibratedReference(null,null,null,saved,null,defaults,defaults,false))
        assertNull(Eph.calibratedReference(handset,null,null,saved,null,defaults,defaults,true).txHz)
        val cfg=Eph.RadioConfig(rxCorrectionHz=30,txCorrectionHz=-40)
        val first=pass().copy(rxBaseHz=reference.rxHz,txBaseHz=reference.txHz!!,radio=cfg)
        val second=first.copy(startMs=start+10000,endMs=start+15000)
        val image=Eph.encode(1,start,start+20000,station,listOf(first,second))
        val b=ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN)
        for(offset in listOf(256,348)) {
            assertEquals(reference.rxHz.toInt(),b.getInt(offset+20))
            assertEquals(reference.txHz!!.toInt(),b.getInt(offset+24))
            assertEquals(30,b.getInt(offset+72))
            assertEquals(-40,b.getInt(offset+76))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectSampleBeyondValidity() {
        Eph.encode(7, start, start + 7000, station, listOf(pass(start + 7000)))
    }
}
