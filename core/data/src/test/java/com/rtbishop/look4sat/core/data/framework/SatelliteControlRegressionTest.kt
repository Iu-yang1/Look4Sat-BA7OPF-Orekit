package com.rtbishop.look4sat.core.data.framework

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SatelliteControlRegressionTest {
    private val models = listOf(
        IcomCivVariant.IC910 to 0x60,
        IcomCivVariant.IC9700 to 0xA2,
        IcomCivVariant.IC9100 to 0x7C
    )

    private fun radio(model: Pair<IcomCivVariant, Int>, wire: SatelliteCivWire) =
        Ic705Controller(null, "simulation", model.second.toByte(), wire, model.first)

    @Test fun ignoredFrequencyWritesAreRejectedOnEitherLegAndSelectedVfo() = runBlocking {
        for (model in models) {
            val wire = SatelliteCivWire(model.second)
            val radio = radio(model, wire)
            assertTrue(radio.connect())
            assertFalse(wire.commands.contains("07"))
            assertTrue(radio.setSplitMode(true))
            wire.ignoreFrequency = true
            assertFalse(model.first.name, radio.setWorkingFrequency(435_105_000))
            assertTrue(wire.mainSelected)
            assertFalse(radio.setTxVfoFrequency(145_905_000))
            assertTrue(wire.mainSelected)
            assertFalse(radio.setFrequency(435_105_000))
            radio.disconnect()
        }
    }

    @Test fun ordinarySplitFallbackAlsoRejectsIgnoredWrites() = runBlocking {
        for (model in models) {
            val wire = SatelliteCivWire(model.second)
            val radio = Ic705Controller(null, "simulation", model.second.toByte(), wire,
                model.first, dedicatedSatelliteMode = false)
            assertTrue(radio.connect())
            assertTrue(radio.setSplitMode(true))
            wire.ignoreFrequency = true
            assertFalse(radio.setWorkingFrequency(435_105_000))
            assertFalse(radio.setTxVfoFrequency(145_905_000))
            assertTrue(wire.mainSelected)
            radio.disconnect()
        }
    }

    @Test fun finalPairIsVerifiedAfterBothWritesAndRxOnlyPreservesTx() = runBlocking {
        for (model in models) {
            val wire = SatelliteCivWire(model.second)
            val radio = radio(model, wire)
            assertTrue(radio.connect())
            assertTrue(radio.setSplitMode(true))
            val pair = radio.tuneAndReadTrackingFrequencies(435_105_000, 145_905_000)
            assertEquals(435_105_000L, pair?.rxHz)
            assertEquals(145_905_000L, pair?.txHz)
            assertTrue(wire.mainSelected)
            wire.writtenSides.clear()
            assertTrue(radio.setWorkingFrequency(435_106_000))
            assertEquals(listOf(true), wire.writtenSides)
            assertEquals(145_905_000L, radio.readTxVfoFrequency())
            assertTrue(wire.mainSelected)
            wire.coupled = true
            assertNull(radio.tuneAndReadTrackingFrequencies(435_107_000, 145_907_000))
            assertTrue(wire.mainSelected)
            radio.disconnect()
        }
    }

    @Test fun missingFinalReadbackAndFailedRoleRestoreCannotSucceed() = runBlocking {
        for (model in models) {
            val wire = SatelliteCivWire(model.second)
            val radio = radio(model, wire)
            assertTrue(radio.connect())
            assertTrue(radio.setSplitMode(true))
            wire.rejectReadAfterWrite = true
            assertNull(radio.tuneAndReadTrackingFrequencies(435_105_000, 145_905_000))
            assertTrue(wire.mainSelected)
            wire.rejectReadAfterWrite = false
            wire.rejectMainAfterWrite = true
            assertFalse(radio.setTxVfoFrequency(145_906_000))
            assertFalse(radio.isConnected)
        }
    }

    @Test fun disconnectRestoresConfirmedOriginalSatelliteAndSplitStates() = runBlocking {
        for (model in models) for (initial in listOf(false, true)) {
            val wire = SatelliteCivWire(model.second).apply { satellite = initial; split = true }
            val radio = radio(model, wire)
            assertTrue(radio.connect())
            assertTrue(radio.setSplitMode(true))
            radio.disconnect()
            assertEquals(model.first.name, initial, wire.satellite)
            assertTrue(wire.split)
        }
    }

    @Test fun unknownInitialLayoutIsNotModifiedAndOperatorChangesArePreserved() = runBlocking {
        for (model in models) {
            val wire = SatelliteCivWire(model.second)
            val radio = radio(model, wire)
            assertTrue(radio.connect())
            wire.unknownSatellite = true
            assertFalse(radio.setSplitMode(true))
            assertFalse(wire.satellite)
            assertFalse(wire.commands.any { it == "16:5A:01" || it == "1A:07:01" })
            wire.unknownSatellite = false
            assertTrue(radio.setSplitMode(true))
            wire.satellite = false
            wire.commands.clear()
            radio.disconnect()
            assertFalse(wire.commands.any { it == "16:5A:01" || it == "1A:07:01" })
        }
    }

    @Test fun partialSetupFailureStillRestoresOwnedSplitChange() = runBlocking {
        for (model in models) {
            val wire = SatelliteCivWire(model.second).apply { split = true; rejectSatelliteWrite = true }
            val radio = radio(model, wire)
            assertTrue(radio.connect())
            assertFalse(radio.setSplitMode(true))
            assertFalse(wire.split)
            radio.disconnect()
            assertTrue(wire.split)
        }
    }

    @Test fun ts2000RejectsWrongAssignmentTraceMemoryOrControlEvenWithSatOn() = runBlocking {
        for (bad in listOf("1000000", "1010100", "1010010", "1010001", "1011000", "101000", "1010002")) {
            val wire = SatelliteTextWire()
            val radio = KenwoodController(wire, KenwoodModel.TS_2000, true)
            assertTrue(radio.connect())
            wire.overrideAfterWrite = bad
            assertFalse(bad, radio.setSplitMode(true))
            radio.disconnect()
        }
    }

    @Test fun ts2000ChecksAllFieldsDuringControlSideSelection() = runBlocking {
        val wire = SatelliteTextWire()
        val radio = KenwoodController(wire, KenwoodModel.TS_2000, true)
        assertTrue(radio.connect())
        assertTrue(radio.setSplitMode(true))
        assertTrue(radio.setVfo(false))
        assertTrue(radio.setVfo(true))
        wire.overrideAfterWrite = "1001000"
        assertFalse(radio.setVfo(false))
        radio.disconnect()
    }

    @Test fun ts2000PreservesMemoryChannelAndAcceptsNamedSatelliteState() = runBlocking {
        val wire = SatelliteTextWire().apply { controls = "0710000"; name = "SAT DEMO" }
        val radio = KenwoodController(wire, KenwoodModel.TS_2000, true)
        assertTrue(radio.connect())
        assertTrue(radio.setSplitMode(true))
        assertEquals("1710000", wire.controls)
        assertTrue(radio.setVfo(false))
        assertEquals("1711000", wire.controls)
        assertTrue(radio.setSplitMode(false))
        assertEquals("0711000", wire.controls)
        radio.disconnect()
        assertEquals("0710000", wire.controls)
    }

    @Test fun ts2000RestoresOwnedLayoutAndPreservesOperatorChanges() = runBlocking {
        for (initial in listOf("0710000", "1700101")) {
            for (operatorChange in listOf(false, true)) {
                val wire = SatelliteTextWire().apply { controls = initial }
                val radio = KenwoodController(wire, KenwoodModel.TS_2000, true)
                assertTrue(radio.connect())
                assertTrue(radio.setSplitMode(true))
                assertTrue(radio.setVfo(false))
                if (operatorChange) wire.controls = "0910000"
                radio.disconnect()
                assertEquals(if (operatorChange) "0910000" else initial, wire.controls)
            }
        }
    }
}

private class SatelliteTextWire : RadioTransport {
    private val pending = java.util.concurrent.ConcurrentLinkedQueue<Byte>()
    var overrideAfterWrite: String? = null
    var controls = "0010000"
    var name = "        "
    override var isConnected = false
    override suspend fun connect(): Boolean { isConnected = true; return true }
    override suspend fun disconnect() { isConnected = false; pending.clear() }
    override suspend fun write(bytes: ByteArray): Boolean {
        val command = bytes.toString(Charsets.US_ASCII).removeSuffix(";")
        val answer = when {
            command == "ID" -> "ID019"
            command == "FA" -> "FA00435100000"
            command == "SA" -> "SA$controls$name"
            command.startsWith("SA") -> {
                controls = overrideAfterWrite ?: if (command == "SA0") "0${controls.drop(1)}" else command.drop(2)
                null
            }
            else -> null
        }
        if (answer != null) pending.addAll((answer + ";").toByteArray().toList())
        return isConnected
    }
    override suspend fun readAvailable(maxBytes: Int): ByteArray =
        buildList { repeat(minOf(maxBytes, 3)) { pending.poll()?.let(::add) } }.toByteArray()
}

private class SatelliteCivWire(private val address: Int) : RadioTransport {
    private val pending = java.util.concurrent.ConcurrentLinkedQueue<Byte>()
    val commands = mutableListOf<String>()
    val writtenSides = mutableListOf<Boolean>()
    var satellite = false
    var split = false
    var mainSelected = true
    var ignoreFrequency = false
    var coupled = false
    var rejectSatelliteWrite = false
    var unknownSatellite = false
    var rejectReadAfterWrite = false
    var rejectMainAfterWrite = false
    private var wrote = false
    private var mainHz = 435_100_000L
    private var subHz = 145_900_000L
    override var isConnected = false
    override suspend fun connect(): Boolean { isConnected = true; return true }
    override suspend fun disconnect() { isConnected = false; pending.clear() }
    private fun reply(command: Int, vararg data: Byte) {
        pending.addAll((byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0xE0.toByte(),
            address.toByte(), command.toByte()) + data + 0xFD.toByte()).toList())
    }
    override suspend fun write(bytes: ByteArray): Boolean {
        if (!isConnected) return false
        val body = bytes.copyOfRange(4, bytes.lastIndex)
        commands += body.joinToString(":") { "%02X".format(it.toInt() and 255) }
        when (val command = body[0].toInt() and 255) {
            7 -> {
                val main = body.getOrNull(1) in listOf(0xD0.toByte(), 0.toByte())
                if (main && wrote && rejectMainAfterWrite) reply(0xFA)
                else { mainSelected = main; reply(0xFB) }
            }
            3 -> if (wrote && rejectReadAfterWrite) reply(0xFA) else
                reply(3, *IcomCivProtocol.encodeFrequencyBcd(if (mainSelected) mainHz else subHz))
            4 -> reply(4, 1, 1)
            5 -> {
                wrote = true
                writtenSides += mainSelected
                if (!ignoreFrequency) {
                    val hz = IcomCivProtocol.decodeFrequencyBcd(body.copyOfRange(1, 6))
                    val delta = hz - if (mainSelected) mainHz else subHz
                    if (mainSelected) mainHz = hz else subHz = hz
                    if (coupled) { if (mainSelected) subHz += delta else mainHz += delta }
                }
                reply(0xFB)
            }
            15 -> if (body.size > 1) { split = body[1] == 1.toByte(); reply(0xFB) }
                else reply(15, if (split) 1 else 0)
            22, 26 -> if (body.size == 3) {
                if (rejectSatelliteWrite) reply(0xFA)
                else { satellite = body[2] == 1.toByte(); reply(0xFB) }
            } else if (unknownSatellite) reply(0xFA)
                else reply(command, body[1], if (satellite) 1 else 0)
            28 -> if (body.size == 3) reply(0xFB) else reply(28, 0, 0)
            37 -> {
                val main = body[1] == 0.toByte()
                if (body.size > 2) {
                    if (!ignoreFrequency) {
                        val hz = IcomCivProtocol.decodeFrequencyBcd(body.copyOfRange(2, 7))
                        if (main) mainHz = hz else subHz = hz
                    }
                    reply(0xFB)
                } else reply(37, body[1], *IcomCivProtocol.encodeFrequencyBcd(if (main) mainHz else subHz))
            }
            else -> reply(0xFB)
        }
        return true
    }
    override suspend fun readAvailable(maxBytes: Int): ByteArray =
        buildList { repeat(minOf(maxBytes, 3)) { pending.poll()?.let(::add) } }.toByteArray()
}
