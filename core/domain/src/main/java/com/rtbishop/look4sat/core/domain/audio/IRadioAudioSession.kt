package com.rtbishop.look4sat.core.domain.audio

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class RadioAudioBackend { UNCONFIGURED, ANDROID_DEVICE, ICOM_WLAN }

@Serializable
data class RadioAudioSettings(
    val backend: RadioAudioBackend = RadioAudioBackend.UNCONFIGURED,
    val rxDeviceKey: String = "",
    val txDeviceKey: String = "",
    val host: String = "",
    val controlPort: Int = 50001,
    val networkCat: Boolean = false,
    val txLatencyMillis: Long = 0
)

data class RadioAudioDevice(val key: String, val name: String, val input: Boolean)

object RadioAudioPolicy {
    fun requireTransmit(settings: RadioAudioSettings, automatic: Boolean) {
        if (settings.backend == RadioAudioBackend.UNCONFIGURED) throw AudioFailure(AudioFailureCode.CONNECTION_REQUIRED)
        if (settings.txLatencyMillis !in -500..1000) throw AudioFailure(AudioFailureCode.TIMING_INVALID)
        if (settings.backend == RadioAudioBackend.ANDROID_DEVICE && settings.txDeviceKey.isBlank())
            throw AudioFailure(AudioFailureCode.OUTPUT_UNAVAILABLE)
    }
    fun requireRoute(expected: String, actual: String?) {
        if (expected.isBlank() || expected != actual) throw AudioFailure(AudioFailureCode.OUTPUT_ROUTE_CHANGED)
    }
    fun requireAutomaticReady(state: RadioAudioState) {
        if (!state.transmittingReady || !state.linkSelfCheckPassed || state.error != null)
            throw AudioFailure(AudioFailureCode.SELF_CHECK_REQUIRED)
    }
}

enum class RadioAudioConnectionPhase { DISCONNECTED, CONNECTING, AUTHENTICATING, NEGOTIATING, READY, RECONNECTING, FAILED }
data class RadioAudioState(
    val receivingReady: Boolean = false,
    val transmittingReady: Boolean = false,
    val route: String = "",
    val generation: Long = 0,
    val error: String? = null,
    val discontinuities: Long = 0,
    val latencyMillis: Long? = null,
    val jitterMillis: Long? = null,
    val linkSelfCheckPassed: Boolean = false,
    val endToEndTimingVerified: Boolean = false,
    val phase: RadioAudioConnectionPhase = RadioAudioConnectionPhase.DISCONNECTED
)

/** Audio connections are independent of the radio's CAT transport. */
interface IRadioAudioSession {
    val state: StateFlow<RadioAudioState>
    fun devices(): List<RadioAudioDevice>
    suspend fun prepare(receive: Boolean = true)
    fun receive(): Flow<TimestampedAudioChunk>
    suspend fun prepareTransmit(automatic: Boolean)
    suspend fun transmit(samples: FloatArray, sampleRate: Int)
    suspend fun stopTransmit()
    suspend fun close()
    fun credentialsConfigured(): Boolean
    fun saveCredentials(username: String, password: String, model: String? = null, config: RadioAudioSettings? = null)
    suspend fun discover(): List<String>
}
