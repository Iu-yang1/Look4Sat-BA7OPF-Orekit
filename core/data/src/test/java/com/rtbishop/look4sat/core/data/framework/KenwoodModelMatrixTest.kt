package com.rtbishop.look4sat.core.data.framework

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class KenwoodModelMatrixTest {
    @Test fun thD74() = exercise(KenwoodModel.TH_D74)
    @Test fun thD75() = exercise(KenwoodModel.TH_D75)
    @Test fun ts2000() = exercise(KenwoodModel.TS_2000)
    @Test fun ts790() = exercise(KenwoodModel.TS_790)
    @Test fun ts990() = exercise(KenwoodModel.TS_990)
    @Test fun ts890() = exercise(KenwoodModel.TS_890)
    @Test fun ts590() = exercise(KenwoodModel.TS_590)
    @Test fun ts590sg() = exercise(KenwoodModel.TS_590SG)

    private fun exercise(model: KenwoodModel) = runBlocking {
        val wire = Wire(model)
        val radio = KenwoodController(wire, model, satelliteLayout = false)
        assertTrue(radio.connect())
        for (mode in listOf("USB", "FM")) {
            assertTrue(radio.setMode(mode))
            assertTrue(radio.setWorkingFrequency(145_910_023))
            assertEquals(radio.quantizeTrackingFrequency(145_910_023), radio.readWorkingFrequency())
            assertEquals(if (model.handheld && mode == "FM") "NFM" else mode, radio.readFrequencyAndMode()?.second)
        }
        wire.ignoreFrequency = true
        assertFalse(radio.setFrequency(145_925_000))
        wire.ignoreMode = true
        assertFalse(radio.setMode("CW"))
        assertFalse(radio.pttOn())
        assertFalse(radio.pttOff())
        assertFalse(wire.commands.any { it.startsWith("TX") })
        radio.disconnect()
        assertFalse(wire.isConnected)
    }

    private class Wire(private val model: KenwoodModel) : RadioTransport {
        override var isConnected = false
        var ignoreFrequency = false
        var ignoreMode = false
        private var frequency = 145_900_000L
        private var mode = if (model.handheld) '6' else '4'
        val commands = mutableListOf<String>()
        private val pending = ArrayDeque<Byte>()
        override suspend fun connect(): Boolean { isConnected = true; return true }
        override suspend fun disconnect() { isConnected = false; pending.clear() }
        override suspend fun readAvailable(maxBytes: Int) =
            ByteArray(minOf(maxBytes, 3, pending.size)) { pending.removeFirst() }

        override suspend fun write(bytes: ByteArray): Boolean {
            val command = bytes.decodeToString().trimEnd('\r', ';')
            commands += command
            val answer = when {
                command == "ID" -> if (model.handheld) "ID ${model.id}" else "ID${model.id}"
                command == "FA" -> "FA${frequency.toString().padStart(11, '0')}"
                command == "FO 1" -> "FO 1,${frequency.toString().padStart(10, '0')},0"
                command == "MD" -> "MD$mode"
                command == "MD 1" -> "MD 1,$mode"
                command == "OM0" -> "OM0$mode"
                command in listOf("FR", "CB", "TB", "DC", "XV") -> command + "0"
                command in listOf("EX0500000", "EX0560000") -> command + "0"
                else -> {
                    if (!ignoreFrequency) {
                        if (command.startsWith("FA")) frequency = command.drop(2).toLong()
                        if (command.startsWith("FQ 1,")) frequency = command.substringAfter(',').toLong()
                    }
                    if (!ignoreMode && (command.startsWith("MD") || command.startsWith("OM0"))) mode = command.last()
                    null
                }
            }
            if (answer != null) pending.addAll((answer + if (model.handheld) "\r" else ";").encodeToByteArray().toList())
            return isConnected
        }
    }
}
