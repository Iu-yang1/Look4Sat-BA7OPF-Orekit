package com.rtbishop.look4sat.feature.settings

import com.rtbishop.look4sat.core.domain.model.RadioControlSettings
import com.rtbishop.look4sat.core.domain.model.RadioModelCatalog

internal fun radioControlTransports(model: String): List<String> {
    return RadioControlSettings.SUPPORTED_TRANSPORTS.filter { transport ->
        transport == RadioControlSettings.TRANSPORT_VOX || model in RadioModelCatalog.modelsForTransport(transport)
    }
}

internal fun voxControlSettings(initial: RadioControlSettings, enabled: Boolean): RadioControlSettings =
    initial.copy(enabled = enabled, catTransport = RadioControlSettings.TRANSPORT_VOX)
