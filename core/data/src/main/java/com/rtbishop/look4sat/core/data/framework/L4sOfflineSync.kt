package com.rtbishop.look4sat.core.data.framework

import com.rtbishop.look4sat.core.domain.repository.OfflineEphemerisStatus
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

internal object L4sOfflineSync {
    suspend fun upload(imageFactory: suspend (Long)->ByteArray, utcNow: ()->Long,
                       command: suspend (ByteArray)->ByteArray?, progress: (Int)->Unit = {}) {
        val transaction=Random.nextLong(1,0x100000000L)
        suspend fun send(data:ByteArray):OfflineEphemerisStatus =
            checkNotNull(command(data)?.let(L4sProtocol::offlineStatus)) {"Offline ephemeris command rejected"}
        fun header(op:Int,size:Int)=ByteArray(size).also {
            it[0]=op.toByte();if(size>=5)L4sProtocol.put32(it,1,transaction)
        }
        suspend fun syncClock() {
            val data=ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).put(1).putLong(utcNow()).array()
            check(send(data).clockValid) {"Handset clock sync failed"}
        }
        suspend fun awaitReady(predicate:(OfflineEphemerisStatus)->Boolean):OfflineEphemerisStatus =
            withTimeout(60000) {
                var status=send(byteArrayOf(0))
                while(!predicate(status)) {
                    check(status.transaction==transaction && status.phase !in 6..7) {"Offline transaction failed"}
                    delay(25);status=send(byteArrayOf(0))
                }
                check(status.transaction==transaction) {"Offline transaction changed"}
                status
            }
        val initial=send(byteArrayOf(0))
        check(!initial.busy) {"Offline ephemeris store is busy"}
        val generation=(initial.generation+1) and 0xffffffffL
        val image=imageFactory(generation)
        require(image.size in 256..65536)
        var started=false
        try {
            syncClock()
            val begin=header(2,13)
            L4sProtocol.put32(begin,5,image.size.toLong())
            L4sProtocol.put32(begin,9,initial.generation)
            started=true;send(begin)
            awaitReady {it.phase==2 && !it.pending}
            var offset=0
            while(offset<image.size) {
                val n=minOf(64,image.size-offset)
                val data=header(3,9+n)
                L4sProtocol.put32(data,5,offset.toLong())
                image.copyInto(data,9,offset,offset+n)
                send(data)
                offset+=n
                awaitReady {it.phase==2 && !it.pending && it.offset==offset.toLong()}
                progress(offset*99/image.size)
            }
            send(header(4,5))
            awaitReady {it.phase==5 && !it.pending && it.generation==generation}
            started=false
            syncClock()
            progress(100)
        } finally {
            if(started) withContext(NonCancellable) {runCatching {command(header(5,5))}}
        }
    }
}
