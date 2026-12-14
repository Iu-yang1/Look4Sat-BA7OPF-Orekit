package com.rtbishop.look4sat.core.domain.model

import com.rtbishop.look4sat.core.domain.model.RadioControlSettings.Companion as Cat

enum class MissingRadio { TX, RX }

data class RadioEndpoint(
    val model: String, val transport: String, val address: String, val protocol: String,
    val baud: Int, val stopBits: Int, val civAddress: Int?, val writable: Boolean
)

/** Runtime routing only. Never serializes credentials or changes stored legacy choices. */
data class RadioLinkPlan(
    val tx: RadioEndpoint?,
    val rx: RadioEndpoint?,
    val single: Boolean,
    val sharedCiv: Boolean,
    val ptt: RadioPttSettings,
    val audio: com.rtbishop.look4sat.core.domain.audio.RadioAudioBackend
) {
    val dualRequired get() = !single && tx != null && rx != null
    companion object {
        fun supports(model: String, transport: String, receiver: Boolean = false) =
            (transport == Cat.TRANSPORT_VOX && !receiver) ||
                model in RadioModelCatalog.modelsForTransport(transport, receiver)

        fun resolve(settings: RadioControlSettings): RadioLinkPlan {
            val primary = settings.radioModel
            val single = settings.splitMode || RadioModelCatalog.requiresSingleRadio(primary)
            val vox = settings.catTransport == Cat.TRANSPORT_VOX
            fun endpoint(config: RadioControlSettings, address: String, receiver: Boolean): RadioEndpoint? {
                if (vox || address.isBlank()) return null
                val descriptor = radioModelDescriptor(config.radioModel)
                val wlan = !receiver && config.radioAudio.networkCat && config.radioModel == Cat.MODEL_ICOM_IC705
                val protocol = when {
                    wlan -> "ICOM_WLAN"
                    config.radioModel == Cat.MODEL_SDR_RIGCTLD -> Cat.TCP_PROTOCOL_HAMLIB
                    config.catTransport == Cat.TRANSPORT_TCP -> config.tcpProtocol
                    else -> descriptor.protocolFamily.name
                }
                return RadioEndpoint(config.radioModel, if (wlan) "WLAN" else config.catTransport,
                    address, protocol, config.baudRate, descriptor.serialStopBits,
                    config.civAddress ?: descriptor.defaultCivAddress,
                    !receiver || settings.rxEndpoint?.allowFrequencyWrites != false)
            }
            val tx = endpoint(settings, settings.txRadioAddress, false)
            val rx = if (single) tx else endpoint(settings.forRxEndpoint(), settings.rxRadioAddress, true)
            val shared = !single && settings.rxEndpoint != null && tx != null && rx != null &&
                tx.address == rx.address && tx.transport == Cat.TRANSPORT_USB && rx.transport == tx.transport &&
                tx.protocol == RadioProtocolFamily.ICOM_CIV.name && rx.protocol == tx.protocol &&
                tx.civAddress != rx.civAddress && tx.baud == rx.baud && tx.stopBits == rx.stopBits
            return RadioLinkPlan(tx, rx, single, shared, settings.ptt.copy(method = settings.pttMethod),
                settings.radioAudio.backend)
        }
    }
}
