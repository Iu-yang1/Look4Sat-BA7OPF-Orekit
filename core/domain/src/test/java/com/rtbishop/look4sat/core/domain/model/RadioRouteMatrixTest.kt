package com.rtbishop.look4sat.core.domain.model

import com.rtbishop.look4sat.core.domain.model.RadioControlSettings.Companion as Cat
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Catalog coverage only. Device acknowledgement and RF verification require separate evidence. */
class RadioRouteMatrixTest {
    @Test fun enumerateEveryRouteAndExcludeUnsupportedReceiverRoles() {
        val rows = mutableListOf("model,transport,protocol,layout,ptt,readback,data,satellite,evidence")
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
                        rows += "$model,VOX,NONE,AUDIO,VOX,false,false,false,catalog"
                        continue
                    }
                    if (descriptor.protocolFamily == RadioProtocolFamily.L4S) assertEquals(Cat.TRANSPORT_USB, transport)
                    val protocols = when {
                        model == Cat.MODEL_SDR_RIGCTLD -> listOf(Cat.TCP_PROTOCOL_HAMLIB)
                        transport == Cat.TRANSPORT_TCP -> Cat.tcpProtocolsFor(model)
                        else -> listOf(descriptor.protocolFamily.name)
                    }
                    val layouts = when {
                        receiver -> listOf("RX")
                        RadioModelCatalog.requiresSingleRadio(model) -> listOf("SINGLE")
                        else -> listOf("SINGLE_OR_PRESET", "TX")
                    }
                    for (protocol in protocols) for (layout in layouts) for (ptt in RadioPttMethod.entries) {
                        if (receiver && ptt != RadioPttMethod.RECEIVE_ONLY) continue
                        if (ptt == RadioPttMethod.CAT && !capabilities.ptt) continue
                        if (ptt == RadioPttMethod.USB_CAT && (transport != Cat.TRANSPORT_USB ||
                                descriptor.protocolFamily == RadioProtocolFamily.L4S)) continue
                        rows += listOf(model, transport, protocol, layout, ptt, capabilities.frequencyReadback,
                            capabilities.dataMode, capabilities.satelliteMode, "catalog").joinToString(",")
                    }
                }
            }
        }
        assertEquals(RadioModelCatalog.supportedModels.toSet() + Cat.MODEL_SDR_RIGCTLD, seen)
        assertEquals(rows.size, rows.distinct().size)
        File("build/reports/cat/routes.csv").apply {
            parentFile.mkdirs()
            writeText(rows.joinToString("\n", postfix = "\n"))
        }
    }
}
