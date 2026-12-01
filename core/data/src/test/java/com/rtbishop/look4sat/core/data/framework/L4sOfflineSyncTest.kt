package com.rtbishop.look4sat.core.data.framework

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class L4sOfflineSyncTest {
    @Test fun uploadVerifiesOffsetsAndCommits() = runBlocking {
        var phase=0
        var generation=7L
        var transaction=0L
        var offset=0L
        var clock=false
        var count=0
        var used=0
        val expected=ByteArray(333){it.toByte()}
        val received=ByteArray(expected.size)
        val progress=mutableListOf<Int>()
        L4sOfflineSync.upload({ gen -> assertEquals(8L,gen);expected },{ 1800000000000L },
            command={p ->
                when(p[0].toInt()) {
                    0 -> Unit
                    1 -> {assertEquals(9,p.size);clock=true}
                    2 -> {transaction=L4sProtocol.u32(p,1);used=L4sProtocol.u32(p,5).toInt()
                        assertEquals(7L,L4sProtocol.u32(p,9));phase=2}
                    3 -> {assertEquals(transaction,L4sProtocol.u32(p,1))
                        assertEquals(offset,L4sProtocol.u32(p,5));assertTrue(p.size<=73)
                        p.copyInto(received,offset.toInt(),9,p.size);offset+=p.size-9}
                    4 -> {assertEquals(used.toLong(),offset);phase=5;generation++;count=1}
                    else -> fail("Unexpected operation")
                }
                ByteArray(18).also {it[0]=1;it[1]=phase.toByte();it[3]=if(clock)1 else 0
                    L4sProtocol.put32(it,4,generation);L4sProtocol.put32(it,8,transaction)
                    L4sProtocol.put32(it,12,offset);L4sProtocol.put16(it,16,count)}
            },progress={progress+=it})
        assertArrayEquals(expected,received)
        assertEquals(100,progress.last())
        assertEquals(5,phase)
    }

    @Test fun rejectedChunkCancelsTransaction() = runBlocking {
        var transaction=0L
        var cancelled=false
        val failure=runCatching {
            L4sOfflineSync.upload({ByteArray(256)},{1800000000000L},command={p ->
                val op=p[0].toInt()
                if(op==3) null else {
                    if(op==2)transaction=L4sProtocol.u32(p,1)
                    if(op==5){assertEquals(transaction,L4sProtocol.u32(p,1));cancelled=true}
                    ByteArray(18).also {it[0]=1;it[1]=if(transaction==0L)0 else 2;it[3]=1
                        L4sProtocol.put32(it,8,transaction)}
                }
            })
        }
        assertTrue(failure.isFailure)
        assertTrue(cancelled)
    }
}
