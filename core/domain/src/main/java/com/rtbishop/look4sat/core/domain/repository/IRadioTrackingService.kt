/*
 * Look4Sat. Amateur radio satellite tracker and pass predictor.
 * Copyright (C) 2019-2026 Arty Bishop and contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.rtbishop.look4sat.core.domain.repository

import com.rtbishop.look4sat.core.domain.model.SatRadio
import com.rtbishop.look4sat.core.domain.utility.CalculatorTuning
import com.rtbishop.look4sat.core.domain.predict.OrbitalObject
import com.rtbishop.look4sat.core.domain.predict.OrbitalPass
import kotlinx.coroutines.flow.StateFlow

enum class PttState {
    OFF,
    ARMING,
    ON,
    ERROR
}

enum class TrackingPhase {
    IDLE,
    INITIALIZING,
    READY,
    ERROR
}

enum class RadioNotice { TX_UNKNOWN, STOP_TO_RETRY, WAIT_WINDOW, CHECK_CONNECTION, CHECK_TUNING }

data class RadioTrackingState(
    val isActive: Boolean = false,
    val trackingPhase: TrackingPhase = TrackingPhase.IDLE,
    val txConnected: Boolean = false,
    val rxConnected: Boolean = false,
    val txFrequencyHz: Long? = null,
    val rxFrequencyHz: Long? = null,
    val txMode: String? = null,
    val rxMode: String? = null,
    val ctcssTone: Double? = null,
    val txBaseFrequencyHz: Long? = null,
    val selectedTransponder: SatRadio? = null,
    val currentPass: OrbitalPass? = null,
    val azimuth: Double = 0.0,
    val elevation: Double = 0.0,
    val distance: Double = 0.0,
    val errorMessage: String? = null,
    val pttState: PttState = PttState.OFF,
    val commandBusy: Boolean = false,
    val modeWarning: String? = null,
    val rangeWarning: String? = null,
    val lastTuneMillis: Long? = null,
    val catModes: String = "",
    val lastCommandError: String? = null,
    val txLeaseId: Long? = null,
    val txLeaseGeneration: Long = 0L,
    val splitMode: Boolean = false,
    val satelliteMode: Boolean = false,
    val nominalTxFrequencyHz: Long? = null,
    val nominalRxFrequencyHz: Long? = null,
    val txDopplerCorrectionHz: Long? = null,
    val rxDopplerCorrectionHz: Long? = null,
    val physicalConnectionCount: Int = 0,
    val remoteRadio: RemoteRadioState? = null,
    val offlineSyncProgress: Int? = null,
    val transmitOwner: RadioTransmitOwner = RadioTransmitOwner.NONE,
    val targetTxFrequencyHz: Long? = null,
    val targetRxFrequencyHz: Long? = null,
    val cwMessagePosition: Int = 0,
    val cwMessageLength: Int = 0,
    val calculatorLinked:Boolean=false,
    val referenceDirty:Boolean=false,
    val transmitPreparing: Boolean = false,
    val catTransmitStateKnown: Boolean = true,
    val catTransmitting: Boolean = false,
    val calculatorReference: com.rtbishop.look4sat.core.domain.utility.CalculatorReference? = null,
    val externalPtt: com.rtbishop.look4sat.core.domain.model.RadioPttMethod? = null,
    val referenceSaveState: ReferenceSaveState = ReferenceSaveState.IDLE,
    val txTuning: RadioTuning? = null,
    val rxTuning: RadioTuning? = null,
    val dualRequired: Boolean = false,
    val waitingForCatWindow: Boolean = false
) {
    val notice: RadioNotice? get() = when {
        pttState == PttState.ERROR || (txConnected && !catTransmitStateKnown) -> RadioNotice.TX_UNKNOWN
        missingRadio != null && isActive -> RadioNotice.STOP_TO_RETRY
        trackingPhase == TrackingPhase.INITIALIZING && waitingForCatWindow -> RadioNotice.WAIT_WINDOW
        !txConnected && !rxConnected && errorMessage != null -> RadioNotice.CHECK_CONNECTION
        isActive && (txTuning?.evidence == TuningEvidence.PARTIAL || rxTuning?.evidence == TuningEvidence.PARTIAL) ->
            RadioNotice.CHECK_TUNING
        else -> null
    }
    val missingRadio get() = when {
        !dualRequired || txConnected == rxConnected -> null
        txConnected -> com.rtbishop.look4sat.core.domain.model.MissingRadio.RX
        else -> com.rtbishop.look4sat.core.domain.model.MissingRadio.TX
    }
    val canRetryRadio get() = missingRadio != null && !isActive && !frequencyEditingLocked && !commandBusy
    val referenceEditingLocked get() = transmitPreparing || txLeaseId!=null || transmitOwner!=RadioTransmitOwner.NONE ||
        offlineSyncProgress!=null || trackingPhase==TrackingPhase.INITIALIZING ||
        (txConnected || rxConnected || remoteRadio?.connected==true) && frequencyEditingLocked
    val frequencyEditingLocked get()=offlineSyncProgress!=null || trackingPhase==TrackingPhase.INITIALIZING || transmitPreparing || txLeaseId!=null ||
        !catTransmitStateKnown || catTransmitting || pttState!=PttState.OFF || transmitOwner!=RadioTransmitOwner.NONE ||
        remoteRadio?.txSource?.let {it!=0}==true || remoteRadio?.nativeMenuOpen==true || remoteRadio?.profileStore?.busy==true ||
        remoteRadio?.handsetMacroStatus?.busy==true || remoteRadio?.nativeProfileSaving==true || remoteRadio?.let {!it.connected || !it.transmitStateKnown}==true
}

interface IRadioTrackingService {
    suspend fun probe(): com.rtbishop.look4sat.core.domain.maintenance.RadioProbe =
        com.rtbishop.look4sat.core.domain.maintenance.RadioProbe(false)
    val state: StateFlow<RadioTrackingState>

    suspend fun connectRadios()
    suspend fun disconnectRadios()
    fun startTracking(pass: OrbitalPass, transponder: SatRadio, txBaseFreqHz: Long?)
    fun stopTracking()
    fun overrideCatModes(uuid: String, modes: String, remember: Boolean) = Unit
    fun setTransponder(transponder: SatRadio)
    fun setTxBaseFrequency(frequencyHz: Long)
    fun adjustTxBaseFrequency(deltaHz: Long)
    fun setRxBaseFrequency(frequencyHz: Long) = Unit
    fun setBaseFrequencies(bases:RadioBaseFrequencies)=Unit
    fun tuneFromCalculator(transponder: SatRadio, tuning: CalculatorTuning) = Unit
    fun setCtcssTone(toneHz: Double?)
    fun setMode(txMode: String, rxMode: String)
    fun setVoicePtt(enabled: Boolean) = Unit
    fun sendCw(text: String, wpm: Int) = Unit
    fun setNativeCwOptions(options: NativeCwOptions) = Unit
    fun syncHandsetCwPresets() = Unit
    fun cancelHandsetCwSync() = Unit
    fun syncOfflineEphemeris(pass: OrbitalPass, observer: com.rtbishop.look4sat.core.domain.predict.GeoPos) = Unit
    fun cancelOfflineEphemerisSync() = Unit
    fun cancelRemoteTransmit() = Unit
    suspend fun applyRadioControlSettings(settings:com.rtbishop.look4sat.core.domain.model.RadioControlSettings):Boolean=false
    suspend fun setAudioForeground(enabled: Boolean) = Unit
    fun setRadioMonitor(enabled: Boolean) = Unit
    fun recordingAction(action: com.rtbishop.look4sat.core.domain.model.RadioRecordingAction) = Unit
    fun saveRecording(destinationUri: String) = Unit
}
