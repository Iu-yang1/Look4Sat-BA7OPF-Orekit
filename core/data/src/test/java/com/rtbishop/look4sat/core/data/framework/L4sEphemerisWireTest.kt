package com.rtbishop.look4sat.core.data.framework

import com.rtbishop.look4sat.core.domain.repository.OfflineEphemeris
import com.rtbishop.look4sat.core.domain.repository.OfflineEphemerisPoint
import com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies
import org.junit.Assert.*
import org.junit.Test

class L4sEphemerisWireTest {
    private val value=OfflineEphemeris("SO-50","01".repeat(16),1796000000,2000,
        List(669){OfflineEphemerisPoint(it%3600,-10,-7000+it)},RadioBaseFrequencies(436795000,145850000),
        10,-20,250,"FM","FM",false,67.0,null,1335500)
    @Test fun layoutAndPageBoundaries() {
        val pack=L4sEphemerisWire.pack(value)
        assertEquals(80,pack.header.size)
        assertEquals(4014,pack.payload.size)
        assertEquals(0x3145344cL,L4sProtocol.u32(pack.header,0))
        assertEquals(669,L4sProtocol.u16(pack.header,8))
        assertEquals(1335500L,L4sProtocol.u32(pack.header,76))
        assertEquals(L4sProtocol.crc(pack.payload),L4sProtocol.u16(pack.header,34))
        assertEquals(1,pack.header[41].toInt())
        assertEquals(0xffffffecL,L4sProtocol.u32(pack.header,24))
        var offset=0
        L4sEphemerisWire.dataChunks(pack.payload).forEach {
            assertEquals(offset,L4sProtocol.u16(it,1))
            assertTrue((80+offset)%256+it.size-3<=256)
            assertArrayEquals(pack.payload.copyOfRange(offset,offset+it.size-3),it.copyOfRange(3,it.size))
            offset+=it.size-3
        }
        assertEquals(pack.payload.size,offset)
        val clock=L4sEphemerisWire.clock(1796000000123L)
        assertEquals(1796000000L,L4sProtocol.u32(clock,1))
        assertEquals(123,L4sProtocol.u16(clock,5))
    }
}
