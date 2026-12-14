package com.rtbishop.look4sat.core.domain.model

import com.rtbishop.look4sat.core.domain.model.RadioControlSettings.Companion as Cat
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Catalog coverage only. Device acknowledgement and RF verification require separate evidence. */
class RadioRouteMatrixTest {
    @Test fun legacyDualSettingsKeepAddressesAndIndependentPttPolarity() {
        val legacy = RadioControlSettings(true, Cat.MODEL_ICOM_IC705, "TX", "RX", "", "", 9600,
            catTransport = Cat.TRANSPORT_USB, ptt = RadioPttSettings(RadioPttMethod.USB_SEPARATE, "KEY", activeHigh = false))
        val plan = RadioLinkPlan.resolve(legacy)
        assertTrue(plan.dualRequired)
        assertEquals("TX", plan.tx?.address)
        assertEquals("RX", plan.rx?.address)
        assertEquals(plan.tx?.model, plan.rx?.model)
        assertFalse(plan.ptt.activeHigh)
        assertEquals("KEY", plan.ptt.usbAddress)
        assertFalse(RadioLinkPlan.resolve(legacy.copy(txRadioAddress = "")).dualRequired)
        val bus = legacy.copy(rxRadioAddress = "TX",
            rxEndpoint = RadioRxEndpoint(Cat.MODEL_ICOM_IC9700, Cat.TRANSPORT_USB, 9600, 0xA2, Cat.TCP_PROTOCOL_RAW_CAT))
        assertTrue(RadioLinkPlan.resolve(bus).sharedCiv)
        assertFalse(RadioLinkPlan.resolve(bus.copy(civAddress = 0xA2)).sharedCiv)
        assertFalse(RadioLinkPlan.resolve(bus.copy(baudRate = 4800)).sharedCiv)
    }

    @Test fun enumerateEveryRouteAndExcludeUnsupportedReceiverRoles() {
        val rows = mutableListOf("model,transport,protocol,layout,ptt,readback,data,satellite,catPtt,split,baud,stopBits,civAddress,evidence,hardware")
        fun record(model: String, transport: String, protocol: String, layout: String, ptt: RadioPttMethod) {
            val descriptor = radioModelDescriptor(model)
            val caps = descriptor.capabilities
            val cat = transport != Cat.TRANSPORT_VOX
            val serial = transport == Cat.TRANSPORT_USB
            val receiver = layout == "DUAL_RX"
            rows += listOf(model, transport, protocol, layout, ptt, cat && caps.frequencyReadback,
                cat && caps.dataMode, cat && caps.satelliteMode, cat && !receiver && caps.ptt,
                cat && caps.singleRadioSplit, if (serial) descriptor.baudRates.joinToString("|") else "",
                if (serial) descriptor.serialStopBits else "",
                descriptor.defaultCivAddress?.takeIf { cat && protocol != Cat.TCP_PROTOCOL_HAMLIB }
                    ?.toString(16).orEmpty(), "catalog", "pending").joinToString(",")
        }
        val seen = mutableSetOf<String>()
        for (transport in Cat.SUPPORTED_TRANSPORTS) {
            for (receiver in listOf(false, true)) {
                for (model in RadioModelCatalog.modelsForTransport(transport, receiver)) {
                    val descriptor = radioModelDescriptor(model)
                    val capabilities = descriptor.capabilities
                    assertEquals(model, descriptor.model)
                    seen += model
                    if (receiver) assertFalse(RadioModelCatalog.requiresSingleRadio(model))
                    if (model == Cat.MODEL_SDR_RIGCTLD) assertTrue(receiver && transport == Cat.TRANSPORT_TCP)
                    if (transport == Cat.TRANSPORT_VOX) {
                        record(model, transport, "NONE", "AUDIO", RadioPttMethod.VOX)
                        continue
                    }
                    if (descriptor.protocolFamily == RadioProtocolFamily.L4S) assertEquals(Cat.TRANSPORT_USB, transport)
                    val protocols = when {
                        model == Cat.MODEL_SDR_RIGCTLD -> listOf(Cat.TCP_PROTOCOL_HAMLIB)
                        transport == Cat.TRANSPORT_TCP -> Cat.tcpProtocolsFor(model)
                        else -> listOf(descriptor.protocolFamily.name)
                    }
                    val layouts = when {
                        receiver -> listOf("DUAL_RX")
                        RadioModelCatalog.requiresSingleRadio(model) -> listOf("SINGLE")
                        else -> listOf(if (capabilities.singleRadioSplit || model == Cat.MODEL_ICOM_IC820)
                            "SINGLE" else "PRESET", "DUAL_TX")
                    }
                    for (protocol in protocols) for (layout in layouts) for (ptt in RadioPttMethod.entries) {
                        if (receiver && ptt != RadioPttMethod.RECEIVE_ONLY) continue
                        if (ptt == RadioPttMethod.CAT && !capabilities.ptt) continue
                        if (ptt == RadioPttMethod.USB_CAT && (transport != Cat.TRANSPORT_USB ||
                                descriptor.protocolFamily == RadioProtocolFamily.L4S)) continue
                        record(model, transport, protocol, layout, ptt)
                    }
                }
            }
        }
        for (key in listOf(RadioPttMethod.CAT, RadioPttMethod.USB_SEPARATE, RadioPttMethod.VOX, RadioPttMethod.RECEIVE_ONLY)) {
            record(Cat.MODEL_ICOM_IC705, "WLAN", "ICOM_WLAN", "SINGLE", key)
        }
        assertEquals(RadioModelCatalog.supportedModels.toSet() + Cat.MODEL_SDR_RIGCTLD, seen)
        assertEquals(rows.size, rows.distinct().size)
        File("build/reports/cat/routes.csv").apply {
            checkNotNull(parentFile).mkdirs()
            writeText(rows.joinToString("\n", postfix = "\n"))
        }
    }
}
