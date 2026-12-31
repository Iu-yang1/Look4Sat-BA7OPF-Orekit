package com.rtbishop.look4sat.core.domain.utility

import com.rtbishop.look4sat.core.domain.model.RadioControlSettings
import com.rtbishop.look4sat.core.domain.model.RadioProtocolFamily
import com.rtbishop.look4sat.core.domain.model.radioModelDescriptor

enum class TrackingMode(val cat: String) {
    FM("FM"), NFM("NFM"), AM("AM"), USB("USB"), LSB("LSB"), CW("CW"), CWR("CW-R"),
    DV("DV"), FM_DATA("DATA-FM"), USB_DATA("USB-D"), LSB_DATA("LSB-D"), RTTY("RTTY")
}

object TrackingPolicy {
    private val separator = Regex("[^A-Z0-9]+")
    fun resolve(raw: String?, model: String, catnum: Int?, info: String = ""): String? {
        val source = raw?.uppercase()?.trim().orEmpty()
        val words = source.split(separator)
        val compact = words.joinToString("")
        val profile = radioModelDescriptor(model)
        val data = profile.capabilities.dataMode && profile.protocolFamily == RadioProtocolFamily.ICOM_CIV
        val explicitData = "DATA" in words || "D" in words || "PKT" in words
        val mode = when {
            compact in setOf("DSTAR", "DV") -> TrackingMode.DV
            compact in setOf("DATAU","PKTUSB","DIG") -> TrackingMode.USB_DATA
            compact in setOf("DATAL","PKTLSB") -> TrackingMode.LSB_DATA
            compact in setOf("PKTFM","PKT") -> TrackingMode.FM_DATA
            "LSB" in words -> if (explicitData) TrackingMode.LSB_DATA else TrackingMode.LSB
            "USB" in words -> if (explicitData) TrackingMode.USB_DATA else TrackingMode.USB
            "NFM" in words || compact in setOf("FMN","NARROWFM") -> TrackingMode.NFM
            "FM" in words -> if (explicitData) TrackingMode.FM_DATA else TrackingMode.FM
            "SSB" in words && "SSTV" !in words -> TrackingMode.USB
            "AM" in words -> TrackingMode.AM
            compact == "CWR" -> TrackingMode.CWR
            "CW" in words -> TrackingMode.CW
            "RTTY" in words -> TrackingMode.RTTY
            "LORA" in words -> null
            "SSTV" in compact || compact.startsWith("ROBOT") || compact.matches(Regex("PD[0-9]+")) -> {
                val hint = info.uppercase().split(separator)
                when {
                    "LSB" in hint -> TrackingMode.LSB
                    "USB" in hint -> TrackingMode.USB
                    "SSB" in words || "SSB" in hint -> null
                    catnum == 25544 || "FM" in hint || "ISS" in hint -> TrackingMode.FM
                    else -> null
                }
            }
            "GMSK" in compact || "GFSK" in compact || "FSK" in compact && "AFSK" !in compact &&
                ("9600" in compact || "9K6" in compact) -> TrackingMode.FM_DATA
            "APRS" in words || "AFSK" in compact || "AX25" in compact && "1200" in compact -> TrackingMode.FM
            "BPSK" in compact || "QPSK" in compact ||
                words.any { it in setOf("FT4","FT8","JTTY","Q65","JT65","WSPR","MSK144") } -> TrackingMode.USB_DATA
            else -> null
        }
        return when (mode) {
            TrackingMode.NFM -> if (profile.capabilities.narrowFm) "NFM" else "FM"
            TrackingMode.DV -> if (model in setOf(RadioControlSettings.MODEL_ICOM_IC705,
                RadioControlSettings.MODEL_ICOM_IC9700)) "DV" else null
            TrackingMode.CWR -> if (profile.protocolFamily == RadioProtocolFamily.ICOM_CIV) "CW-R" else "CW"
            TrackingMode.USB_DATA -> if (data) mode.cat else "USB"
            TrackingMode.LSB_DATA -> if (data) mode.cat else "LSB"
            TrackingMode.FM_DATA -> if (data) mode.cat else "FM"
            else -> mode?.cat
        }
    }

    private val hfTx = listOf(1_800_000L..2_000_000L, 3_500_000L..4_000_000L, 5_330_000L..5_405_000L,
        7_000_000L..7_300_000L, 10_100_000L..10_150_000L, 14_000_000L..14_350_000L,
        18_068_000L..18_168_000L, 21_000_000L..21_450_000L, 24_890_000L..24_990_000L,
        28_000_000L..29_700_000L, 50_000_000L..54_000_000L)

    // Never compare a Doppler-shifted ground frequency with the satellite passband.
    // Device-specific limits and region restrictions are still enforced by the driver.
    fun accepts(model: String, hz: Long, receive: Boolean, deviceRange: LongRange? = null): Boolean {
        if (hz <= 0 || deviceRange != null && hz !in deviceRange) return false
        return when (model) {
            RadioControlSettings.MODEL_VERO_N76 -> hz in 136_000_000L..174_000_000L || hz in 400_000_000L..480_000_000L
            RadioControlSettings.MODEL_ICOM_IC705 -> if (receive)
                hz in 30_000L..199_999_999L || hz in 400_000_000L..470_000_000L
                else hfTx.any { hz in it } || hz in 144_000_000L..148_000_000L || hz in 430_000_000L..450_000_000L
            RadioControlSettings.MODEL_ICOM_IC9700 -> if (receive)
                hz in 136_000_000L..174_000_000L || hz in 420_000_000L..480_000_000L || hz in 1_240_000_000L..1_320_000_000L
                else hz in 144_000_000L..148_000_000L || hz in 430_000_000L..450_000_000L || hz in 1_240_000_000L..1_300_000_000L
            else -> when (radioModelDescriptor(model).protocolFamily) {
                RadioProtocolFamily.L4S -> hz <= 0xfffffffaL
                RadioProtocolFamily.YAESU_CAT -> hz <= 999_999_990L
                RadioProtocolFamily.ICOM_CIV -> hz <= 9_999_999_999L
                else -> hz <= 99_999_999_999L
            }
        }
    }
}
