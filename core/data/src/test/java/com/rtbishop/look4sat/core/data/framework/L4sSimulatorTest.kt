package com.rtbishop.look4sat.core.data.framework

import com.rtbishop.look4sat.core.domain.repository.CwTransmitState
import com.rtbishop.look4sat.core.domain.repository.FrequencyPairResult
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Optional cross-language integration: tools/l4s/simulator.py runs the production C protocol core. */
class L4sSimulatorTest {
    @Test fun permanentReferencesInProductionCFirmwareSurviveReconnectAndRemainInTheirSlot() = runBlocking {
        val port=System.getenv("L4S_SIMULATOR_PORT")?.toIntOrNull()
        assumeTrue("Set L4S_SIMULATOR_PORT to the production C simulator",port!=null)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val radio=L4sController(SocketTransport(checkNotNull(port)),scope)
        try {
            assertTrue(radio.connect())
            assertTrue(radio.remoteState.value.capabilities!!.persistentBaseFrequencies)
            assertTrue(radio.selectSatelliteProfile("REFERENCE SAVE TEST","reference-save"))
            val bases=com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(435123000,145923000)
            val generation=radio.remoteState.value.nativeProfileGeneration
            assertFalse(radio.saveTrackingBasesForReference(bases,(generation!!+1) and 0xffffffffL))
            assertTrue(radio.saveTrackingBasesForReference(bases,generation))
            assertEquals(bases,radio.remoteState.value.nativeBaseFrequencies)
            assertTrue(radio.remoteState.value.nativeProfileValid)
            assertFalse(radio.remoteState.value.nativeProfileSaving)
            radio.disconnect()
            assertTrue(radio.connect())
            assertTrue(radio.selectSatelliteProfile("REFERENCE SAVE TEST","reference-save"))
            assertEquals(bases,radio.remoteState.value.nativeBaseFrequencies)
            assertTrue(radio.selectSatelliteProfile("ANOTHER SATELLITE","other-reference"))
            assertFalse(bases==radio.remoteState.value.nativeBaseFrequencies)
        } finally {radio.disconnect();scope.cancel()}
    }

    @Test fun kotlinControllerInteroperatesWithProductionCStateMachine() = runBlocking {
        val port=System.getenv("L4S_SIMULATOR_PORT")?.toIntOrNull()
        assumeTrue("Set L4S_SIMULATOR_PORT to a running hardware-free C-core simulator",port!=null)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val diagnostics=com.rtbishop.look4sat.core.domain.control.ControlDiagnosticsBuffer()
        val radio=L4sController(SocketTransport(checkNotNull(port)),scope,diagnostics=diagnostics,tuningStepHz={250L})
        try {
            assertTrue(radio.connect())
            assertTrue(radio.remoteState.value.capabilities!!.satelliteProfiles)
            assertTrue(radio.remoteState.value.capabilities!!.transactionalProfileStore)
            assertEquals(4,radio.remoteState.value.capabilities!!.handsetMacroSlots)
            val profileStatus=checkNotNull(radio.profileStoreCommand(byteArrayOf(0))?.let(L4sProtocol::storeStatus))
            assertEquals(56,profileStatus.capacity)
            for(slot in 0..55) assertEquals(88,checkNotNull(radio.profileStoreCommand(byteArrayOf(1,slot.toByte()))).size)
            assertTrue(radio.remoteState.value.capabilities!!.transactionalProfileStore)
            val store=checkNotNull(radio.profileStoreCommand(byteArrayOf(0)))
            assertEquals(23,store.size);assertFalse(checkNotNull(L4sProtocol.storeStatus(store)).busy)
            assertEquals(88,checkNotNull(radio.profileStoreCommand(byteArrayOf(1,0))).size)
            assertTrue(radio.selectSatelliteProfile("TEST SATELLITE","test-transponder"))
            assertTrue(radio.updateTrackingBases(com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(435100000,145900000)))
            assertEquals(250L,radio.remoteState.value.nativeStepHz)
            assertEquals(435100000L,radio.remoteState.value.nativeBaseFrequencies!!.rxHz)
            assertTrue(radio.remoteState.value.capabilities!!.cwOptions)
            val options=com.rtbishop.look4sat.core.domain.repository.NativeCwOptions(25,70,4,45,3,12)
            if(radio.remoteState.value.capabilities!!.persistentCwOptions) {
                assertTrue(radio.setNativeCwOptions(options))
                assertEquals(options.copy(modified=true),radio.remoteState.value.nativeCwOptions)
            } else {
                assertFalse(radio.setNativeCwOptions(options)) // Older firmware must never silently fall back to RAM.
            }
            val staged=HandsetMacroSync.stage(List(4){"CQ F${it+1}"},123,
                radio.remoteState.value.capabilities!!.handsetMacroSlots) {radio.handsetMacroCommand(it)}
            assertTrue(staged.waitingForConfirmation)
            assertFalse(radio.pttOn())
            assertEquals(FrequencyPairResult.HELD,radio.setTrackingFrequencies(435101000,145901000))
            assertNotNull(radio.handsetMacroCommand(byteArrayOf(4)))
            withTimeout(5000) {radio.remoteState.first {it.handsetMacroStatus?.busy==false}}
            assertTrue(radio.setSplitModes("FM","FM"))
            assertEquals(FrequencyPairResult.APPLIED,radio.setTrackingFrequencies(435100006,145900004))
            assertEquals(435100000L,radio.remoteState.value.rxFrequencyHz)
            assertEquals(145900000L,radio.remoteState.value.txFrequencyHz)
            assertTrue(radio.configureTxCtcss(67.0))
            val started=radio.pttOn()
            assertTrue("${radio.remoteState.value}\n${diagnostics.exportText()}",started)
            assertFalse(radio.setNativeCwOptions(options.copy(wpm=30)))
            assertTrue(radio.remoteState.value.capabilities!!.trackingDisplay)
            assertTrue(radio.updateTrackingDisplay(com.rtbishop.look4sat.core.domain.repository.RadioTrackingDisplay("TEST",137.0,34.0,
                secondsUntilAos=120,secondsUntilLos=600,passPhase=1)))
            assertEquals(FrequencyPairResult.HELD,radio.setTrackingFrequencies(435101000,145901000))
            assertEquals(435100000L,radio.readWorkingFrequency())
            assertEquals(145900000L,radio.readTxVfoFrequency())
            assertTrue(radio.pttOff())
            assertEquals(FrequencyPairResult.APPLIED,radio.setTrackingFrequencies(435101000,145901000))
            assertTrue(radio.setSplitModes("CW","CW"))
            assertTrue(radio.configureTxCtcss(null))
            assertTrue(radio.startCw("CQ TEST",20))
            val heldRevision=radio.remoteState.value.appliedRevision
            withTimeout(5000) { radio.remoteState.first { it.cwState==CwTransmitState.DONE } }
            assertEquals(2,radio.remoteState.value.txSource) // operation held until STOP, including chunk boundaries
            assertTrue(radio.remoteState.value.toString(),radio.startCw("DE TEST",20))
            withTimeout(5000) { radio.remoteState.first { it.cwState==CwTransmitState.DONE } }
            assertEquals(heldRevision,radio.remoteState.value.appliedRevision)
            assertTrue(radio.pttOff())
        } finally {
            radio.disconnect();scope.cancel()
        }
    }

    @Test fun permanentCwSaveInProductionCFirmwareSurvivesReconnect() = runBlocking {
        val port=System.getenv("L4S_SIMULATOR_PORT")?.toIntOrNull()
        assumeTrue("Set L4S_SIMULATOR_PORT to the production C simulator",port!=null)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val radio=L4sController(SocketTransport(checkNotNull(port)),scope)
        try {
            assertTrue(radio.connect())
            assertTrue(radio.selectSatelliteProfile("CW SAVE TEST","cw-persistence"))
            val options=com.rtbishop.look4sat.core.domain.repository.NativeCwOptions(31,85,5,52,2,15)
            if(radio.remoteState.value.capabilities!!.persistentCwOptions) {
                assertTrue(radio.setNativeCwOptions(options))
                assertEquals(com.rtbishop.look4sat.core.domain.repository.NativeCwSaveState.SAVED,radio.remoteState.value.nativeCwSaveState)
                radio.disconnect()
                assertTrue(radio.connect());assertTrue(radio.selectSatelliteProfile("CW SAVE TEST","cw-persistence"))
                withTimeout(5000) {radio.remoteState.first {it.nativeCwOptions?.copy(modified=false)==options}}
                assertTrue(radio.remoteState.value.nativeProfileValid)
                assertEquals(options.wpm,radio.remoteState.value.nativeCwWpm)
            } else assertFalse(radio.setNativeCwOptions(options))
        } finally {radio.disconnect();scope.cancel()}
    }

    @Test fun realKotlinImageCommitsInProductionCFirmwareAndSurvivesReconnect() = runBlocking {
        val port=System.getenv("L4S_SIMULATOR_PORT")?.toIntOrNull()
        assumeTrue("Set L4S_SIMULATOR_PORT to the production C simulator",port!=null)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        var utc=1796000000000L
        val radio=L4sController(SocketTransport(checkNotNull(port)),scope,utcNow={utc})
        try {
            assertTrue(radio.connect())
            assertTrue(radio.remoteState.value.capabilities!!.offlineEphemeris)
            assertTrue(radio.remoteState.value.offlineEphemerisStatus!!.clockValid)
            val eph=com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris
            val before=checkNotNull(radio.offlineEphemerisCommand(byteArrayOf(0))?.let(L4sProtocol::offlineStatus))
            val passes=(1..2).map { index ->
                val start=utc+120000L*index
                com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris.Pass(
                    27607,start,start+10000,436795000,145850000,ByteArray(16){it.toByte()},"SO-50",
                    com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris.RadioConfig(
                        stepHz=10,txToneTenths=670,rxCorrectionHz=10,txCorrectionHz=-20)
                ) { t -> com.rtbishop.look4sat.core.domain.predict.OrbitalPos(
                    azimuth=Math.toRadians(359.0+(t-start)/1000.0),
                    elevation=Math.toRadians(20.0),distanceRate=-2.5+(t-start)/2000.0) }
            }
            val progress=mutableListOf<Int>()
            L4sOfflineSync.upload({ gen -> eph.encode(gen,utc,utc+400000,
                com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris.Station(280000000,1150000000,50),
                passes,intervalMs=1000) },{utc},command={radio.offlineEphemerisCommand(it)},progress={progress+=it})
            val committed=checkNotNull(radio.offlineEphemerisCommand(byteArrayOf(0))?.let(L4sProtocol::offlineStatus))
            assertEquals((before.generation+1) and 0xffffffffL,committed.generation)
            assertEquals(2,committed.count)
            assertEquals(100,progress.last())
            radio.disconnect()
            utc+=30000
            assertTrue(radio.connect())
            assertTrue(radio.remoteState.value.offlineEphemerisStatus!!.clockValid)
            val recovered=checkNotNull(radio.offlineEphemerisCommand(byteArrayOf(0))?.let(L4sProtocol::offlineStatus))
            assertEquals(committed.generation,recovered.generation)
            assertEquals(2,recovered.count)
        } finally {
            radio.disconnect();scope.cancel()
        }
    }

    private class SocketTransport(private val port:Int):RadioTransport {
        private var socket:Socket?=null
        override val isConnected get()=socket?.let { it.isConnected && !it.isClosed }==true
        override suspend fun connect():Boolean {
            socket=Socket().apply { connect(InetSocketAddress("127.0.0.1",this@SocketTransport.port),2000);tcpNoDelay=true }
            return true
        }
        override suspend fun disconnect() { socket?.close();socket=null }
        override suspend fun write(bytes:ByteArray):Boolean {
            socket!!.getOutputStream().apply { write(bytes);flush() };return true
        }
        override suspend fun readAvailable(maxBytes:Int):ByteArray {
            val input=socket!!.getInputStream()
            val n=minOf(input.available(),maxBytes)
            if(n==0)return byteArrayOf()
            val p=ByteArray(n);val read=input.read(p)
            return if(read>0)p.copyOf(read)else byteArrayOf()
        }
    }
}
