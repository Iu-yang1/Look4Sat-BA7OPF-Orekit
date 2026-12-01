package com.rtbishop.look4sat.core.data.framework

import com.rtbishop.look4sat.core.domain.repository.OfflineEphemeris
import com.rtbishop.look4sat.core.domain.utility.CtcssTones
import kotlin.math.roundToInt

/** L4E1: little-endian, firmware assigns generation and commits header last. */
internal object L4sEphemerisWire {
    data class Pack(val header: ByteArray, val payload: ByteArray)

    fun pack(value: OfflineEphemeris): Pack {
        require(value.startUtcSeconds in 1577836800L..(0xffffffffL - 86400L))
        require(value.stepMillis in 1000..30000 && value.points.size in 2..OfflineEphemeris.MAX_POINTS)
        require((value.points.size-1L)*value.stepMillis <= 14_400_000)
        require(value.losOffsetMillis in 1L..(value.points.size-1L)*value.stepMillis)
        require(value.bases.rxHz in 18_000_000L..1_300_000_000L &&
            value.bases.txHz?.let { it in 18_000_000L..1_300_000_000L } != false)
        require(value.rxCorrectionHz in -100_000L..100_000L && value.txCorrectionHz in -100_000L..100_000L)
        require(value.tuningStepHz in 10L..10_000L && value.tuningStepHz % 10L == 0L)
        val rx = requireNotNull(L4sProtocol.modeNumber(value.rxMode))
        val tx = requireNotNull(L4sProtocol.modeNumber(value.txMode))
        require(tx == 0 || tx == 3)
        fun tone(hz: Double?): Int {
            if (hz == null || hz == 0.0) return 0
            require(hz.isFinite())
            val index = CtcssTones.tenths.indexOf((hz * 10).roundToInt())
            require(index >= 0) { "Unsupported CTCSS tone" }
            return index + 1
        }
        val payload = ByteArray(value.points.size * OfflineEphemeris.SAMPLE_SIZE)
        value.points.forEachIndexed { i, p ->
            require(p.azimuthTenths in 0..3599 && p.elevationTenths in -900..900 &&
                p.rangeRateMps in -12000..12000)
            L4sProtocol.put16(payload,i*6,p.azimuthTenths)
            L4sProtocol.put16(payload,i*6+2,p.elevationTenths)
            L4sProtocol.put16(payload,i*6+4,p.rangeRateMps)
        }
        val h = ByteArray(OfflineEphemeris.HEADER_SIZE)
        L4sProtocol.put32(h,0,0x3145344c)
        L4sProtocol.put32(h,4,value.startUtcSeconds)
        L4sProtocol.put16(h,8,value.points.size)
        L4sProtocol.put16(h,10,value.stepMillis)
        L4sProtocol.put32(h,12,value.bases.rxHz)
        L4sProtocol.put32(h,16,value.bases.txHz ?: 0)
        L4sProtocol.put32(h,20,value.rxCorrectionHz)
        L4sProtocol.put32(h,24,value.txCorrectionHz)
        L4sProtocol.put16(h,32,value.tuningStepHz.toInt())
        L4sProtocol.put16(h,34,L4sProtocol.crc(payload))
        h[38] = rx.toByte(); h[39] = tx.toByte()
        h[40] = if(value.narrow) 1 else 0
        h[41] = tone(value.txCtcssHz).toByte(); h[42] = tone(value.rxCtcssHz).toByte()
        require(value.profileKey.matches(Regex("[0-9a-fA-F]{32}")))
        for(i in 0 until 16) h[44+i]=value.profileKey.substring(i*2,i*2+2).toInt(16).toByte()
        value.name.take(16).map { if(it in ' '..'~')it else '?' }.joinToString("")
            .toByteArray(Charsets.US_ASCII).copyInto(h,60)
        L4sProtocol.put32(h,76,value.losOffsetMillis)
        return Pack(h,payload)
    }

    fun dataChunks(payload: ByteArray): Sequence<ByteArray> = sequence {
        var offset=0
        while(offset<payload.size) {
            val size=minOf(100,payload.size-offset,256-(OfflineEphemeris.HEADER_SIZE+offset)%256)
            val command=ByteArray(size+3);command[0]=2
            L4sProtocol.put16(command,1,offset)
            payload.copyInto(command,3,offset,offset+size)
            yield(command)
            offset+=size
        }
    }

    fun clock(utcMillis: Long): ByteArray = ByteArray(7).also {
        it[0]=0
        L4sProtocol.put32(it,1,utcMillis/1000)
        L4sProtocol.put16(it,5,(utcMillis%1000).toInt())
    }
}
