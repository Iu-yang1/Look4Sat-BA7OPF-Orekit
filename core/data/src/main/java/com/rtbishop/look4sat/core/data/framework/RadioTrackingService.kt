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
package com.rtbishop.look4sat.core.data.framework

import android.bluetooth.BluetoothManager
import android.util.Log
import com.rtbishop.look4sat.core.domain.utility.TrackingPolicy
import com.rtbishop.look4sat.core.domain.model.RadioControlSettings
import com.rtbishop.look4sat.core.domain.model.SatRadio
import com.rtbishop.look4sat.core.domain.model.parseRadioTcpEndpoint
import com.rtbishop.look4sat.core.domain.control.ControlDiagnosticSeverity
import com.rtbishop.look4sat.core.domain.control.ControlDiagnosticSource
import com.rtbishop.look4sat.core.domain.control.IControlDiagnostics
import com.rtbishop.look4sat.core.domain.control.NoOpControlDiagnostics
import com.rtbishop.look4sat.core.domain.ft4.IFt4TransmitCoordinator
import com.rtbishop.look4sat.core.domain.ft4.TxLease
import com.rtbishop.look4sat.core.domain.ft4.TxRequest
import com.rtbishop.look4sat.core.domain.predict.OrbitalPass
import com.rtbishop.look4sat.core.domain.repository.RadioTuning
import com.rtbishop.look4sat.core.domain.model.RadioLinkPlan
import com.rtbishop.look4sat.core.domain.model.MissingRadio
import com.rtbishop.look4sat.core.domain.repository.TuningEvidence
import com.rtbishop.look4sat.core.domain.repository.IRadioController
import com.rtbishop.look4sat.core.domain.repository.IRadioTrackingService
import com.rtbishop.look4sat.core.domain.repository.ISatelliteRepo
import com.rtbishop.look4sat.core.domain.repository.ISettingsRepo
import com.rtbishop.look4sat.core.domain.repository.RadioTrackingState
import com.rtbishop.look4sat.core.domain.repository.PttState
import com.rtbishop.look4sat.core.domain.repository.TrackingPhase
import com.rtbishop.look4sat.core.domain.repository.FrequencyPairResult
import com.rtbishop.look4sat.core.domain.repository.CwTransmitState
import com.rtbishop.look4sat.core.domain.repository.CwTransmitText
import com.rtbishop.look4sat.core.domain.repository.RadioTransmitOwner
import com.rtbishop.look4sat.core.domain.time.IDisciplinedClock
import com.rtbishop.look4sat.core.domain.utility.DialFollowPolicy
import com.rtbishop.look4sat.core.domain.utility.DialFollowState
import com.rtbishop.look4sat.core.domain.utility.DialFrequencyReference
import com.rtbishop.look4sat.core.domain.utility.DialLeg
import com.rtbishop.look4sat.core.domain.utility.TransponderMapper
import com.rtbishop.look4sat.core.domain.utility.DopplerFrequencyCalculator
import com.rtbishop.look4sat.core.domain.utility.CalculatorTuning
import com.rtbishop.look4sat.core.domain.utility.frequencies
import com.rtbishop.look4sat.core.domain.utility.defaultTxCtcssHz
import com.rtbishop.look4sat.core.domain.repository.radioContextKey
import com.rtbishop.look4sat.core.domain.ft4.Ft4CatWindow
import com.rtbishop.look4sat.core.domain.model.RadioPttMethod
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class RadioTrackingService(
    private val appScope: CoroutineScope,
    private val bluetoothManager: BluetoothManager?,
    private val satelliteRepo: ISatelliteRepo,
    private val settingsRepo: ISettingsRepo,
    private val clock: IDisciplinedClock,
    private val controllerFactory: ((Boolean, String) -> IRadioController)? = null,
    private val transportFactory: ((String, String, Int, Int) -> RadioTransport)? = null,
    private val diagnostics: IControlDiagnostics = NoOpControlDiagnostics,
    private val n76AudioFactory: ((String) -> N76Audio)? = null,
    private val n76RecordingFactory: (() -> N76Recording)? = null,
    private val wlanCatTransportFactory: (() -> RadioTransport)? = null,
    private val settingsDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val wlanError: () -> String? = { null }
) : IRadioTrackingService, IFt4TransmitCoordinator {

    private val tag = "RadioTracking"
    override suspend fun setAudioForeground(enabled: Boolean) {
        txController?.setAudioForeground(enabled)
    }
    override fun setRadioMonitor(enabled: Boolean) = changeRadioSettings {
        if (txController?.setRadioMonitor(enabled) != true) failTrackingCommand("Radio monitor was not acknowledged")
    }
    override fun recordingAction(action: com.rtbishop.look4sat.core.domain.model.RadioRecordingAction) {
        recordingOperation { it.recordingAction(action) }
    }
    override fun saveRecording(destinationUri: String) {
        recordingOperation { it.saveRecording(destinationUri) }
    }
    private fun recordingOperation(operation: suspend (IRadioController) -> Boolean) {
        appScope.launch {
            try {
                val radio = txController
                if (radio == null || !operation(radio)) {
                    val remote = radio?.remoteState?.value
                    if (remote?.recordingError == null && remote?.recordingExportError == null)
                        failTrackingCommand(remote?.error ?: "Recording operation failed")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { failTrackingCommand(error.message ?: "Recording operation failed") }
        }
    }
    private val _state = MutableStateFlow(RadioTrackingState())
    override val state: StateFlow<RadioTrackingState> = _state

    private var txController: IRadioController? = null
    private var rxController: IRadioController? = null
    @Volatile private var usbPttTransport: RadioTransport? = null
    @Volatile private var separateUsbPtt = false
    private var connectedCatPttSupported = true
    private var trackingJob: Job? = null
    private var remoteMonitorJob: Job? = null
    @Volatile private var calculatorTuning: CalculatorTuning? = null
    @Volatile private var nativeBaseOverride: com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies? = null
    private var confirmedRadioReference: Pair<String,com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies>? = null
    @Volatile private var ctcssExplicit = false
    private var manualJob: Job? = null
    private var macroSyncJob: Job? = null
    private var offlineSyncJob: Job? = null

    override fun cancelOfflineEphemerisSync() { offlineSyncJob?.cancel() }

    override fun syncOfflineEphemeris(pass: OrbitalPass, observer: com.rtbishop.look4sat.core.domain.predict.GeoPos) {
        if (offlineSyncJob?.isActive==true || userFrequencyEditingBlocked()) return
        val radio=txController ?: return
        val transponder=_state.value.selectedTransponder ?: return
        if(transponder.catnum!=pass.catNum || radio.remoteState?.value?.capabilities?.offlineEphemeris!=true) return
        val keyString=com.rtbishop.look4sat.core.domain.repository.radioSatelliteProfileKey(pass.name,transponder.uuid)
        val key=keyString.chunked(2).map {it.toInt(16).toByte()}.toByteArray()
        val txMode=controlUplinkMode(transponder)
        val rxMode=controlDownlinkMode(transponder,txMode)
        fun modeId(value:String?):Int?=when(value) {
            "FM","NFM" -> 0
            "AM" -> 1
            "USB" -> 2
            "CW" -> 3
            else -> null
        }
        val name=pass.name.take(16).map {if(it in ' '..'~')it else '?'}.joinToString("")
        offlineSyncJob=appScope.launch {
            pendingControls.incrementAndGet()
            _state.update {it.copy(offlineSyncProgress=0)}
            try {
                val wasTracking=_state.value.isActive
                trackingJob?.cancelAndJoin();trackingJob=null
                _state.update {it.copy(isActive=false,trackingPhase=TrackingPhase.IDLE)}
                val now=clock.nowMillis()
                val session=satelliteRepo.orbit.openSession(pass.orbitalObject)
                val (bases,radioConfig)=transmitMutex.withLock {
                    check(txController===radio && radio.isConnected && !hasTransmitClaim)
                    val current=_state.value
                    check(current.selectedTransponder?.uuid==transponder.uuid)
                    var remote=checkNotNull(radio.refreshNativeProfile()) {"Cannot read the handset reference"}
                    if(remote.nativeProfileKey!=keyString) {
                        check(radio.selectSatelliteProfile(pass.name,transponder.uuid)) {"Cannot select the offline profile"}
                        remote=checkNotNull(radio.refreshNativeProfile()) {"Cannot read the selected profile"}
                    }
                    check(remote.nativeProfileKey==keyString && !remote.nativeMenuOpen && remote.txSource==0 &&
                        remote.profileStore?.busy!=true) {"Handset profile is not ready"}
                    val offset=if(DopplerFrequencyCalculator.isLinearTransponder(transponder))
                        DopplerFrequencyCalculator.parseOffsetHz(settingsRepo.getSatelliteOffset(pass.catNum)) else 0L
                    val calibrated=calculatorTuning?.frequencies(transponder,session.position(observer,now),offset)?.let {
                        com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(it.nominalRxHz,it.nominalTxHz)
                    }
                    val center=transponder.uplinkCenterFrequency()
                    val defaultRx=(center?.let {TransponderMapper.mapUplinkToDownlink(it,transponder)}
                        ?: transponder.downlinkLow)?.plus(offset)
                    // Resolve one coherent satellite-domain reference. Native radio corrections
                    // remain separate in L4E2, so the handset applies each correction exactly once.
                    val handset=remote.nativeBaseFrequencies
                    val useHandset=remote.nativeSettingsModified &&
                        (remote.nativeProfileGeneration!=current.remoteRadio?.nativeProfileGeneration || !current.referenceDirty)
                    val bases=(handset.takeIf {useHandset} ?: calibrated ?: nativeBaseOverride
                        ?: savedBaseFrequencies(transponder) ?: current.nominalRxFrequencyHz?.takeIf {wasTracking || current.referenceDirty}?.let {
                            com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(it,current.nominalTxFrequencyHz)
                        } ?: handset.takeIf {remote.nativeProfileValid} ?: defaultRx?.let {
                            com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(it,center)
                        }) ?: error("No calibrated satellite reference")
                    val txId=if(bases.txHz==null)0 else modeId(txMode)
                    // Offline records cannot contain a missing mode. Preserve the actual
                    // handset RX mode when the service needs an external demodulator.
                    val rxId=modeId(rxMode ?: remote.rxMode)
                    check(transponder.uplinkLow != null || bases.txHz == null) { "Receive-only profile contains an uplink" }
                    check(rxId!=null && txId in listOf(0,3)) {"Offline mode is not supported by the handset"}
                    val config=com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris.RadioConfig(
                        rxMode=rxId,txMode=checkNotNull(txId),narrow=if(rxMode=="NFM"||txMode=="NFM")1 else 0,
                        stepHz=com.rtbishop.look4sat.core.domain.repository.normalizeL4sStep(settingsRepo.radioControlSettings.value.l4sDopplerStepHz).toInt(),
                        txToneTenths=if(txId==0 && bases.txHz!=null)kotlin.math.round((current.ctcssTone ?: 0.0)*10).toInt() else 0,
                        rxToneTenths=if(rxId==0)kotlin.math.round((remote.rxCtcssHz ?: 0.0)*10).toInt() else 0,
                        rxCorrectionHz=remote.nativeRxCorrectionHz.toInt(),
                        txCorrectionHz=if(bases.txHz!=null)remote.nativeTxCorrectionHz.toInt() else 0)
                    bases to config
                }
                val rx=bases.rxHz
                val tx=bases.txHz ?: 0L
                val limits = radio.remoteState?.value?.capabilities?.let { it.minimumRxHz..it.maximumRxHz }
                val imageFactory: suspend (Long)->ByteArray = {generation ->
                    withContext(kotlinx.coroutines.Dispatchers.Default) {
                        val eph=com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris
                        val validity=minOf(now+86400000L,session.position(observer,now).orbitValidUntilMillis ?: Long.MAX_VALUE)
                        val interval=eph.TRACKING_INTERVAL_MS
                        check(validity>now) {"Orbit data has expired"}
                        val context=currentCoroutineContext()
                        val windows=(listOf(pass)+session.passes(observer,now,validity){context.ensureActive()})
                            .distinctBy {it.aosTime/1000}.filter {it.losTime>now && it.losTime+interval<=validity && !it.hasDecayed}
                            .sortedBy {it.aosTime}
                        var used=eph.BANK_HEADER
                        val records=windows.mapNotNull {window ->
                            val start=maxOf(window.aosTime,now)
                            val size=eph.PASS_HEADER+6*((window.losTime-start+interval-1)/interval+1)
                            if(size>eph.BANK_SIZE-used) null else {
                                used+=size.toInt()
                                com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris.Pass(
                                    pass.catNum,start,window.losTime,rx,tx,key,name,radioConfig) {t ->
                                        context.ensureActive()
                                        val point = session.position(observer,t)
                                        val ground = com.rtbishop.look4sat.core.domain.repository.l4sTrackingTarget(
                                            point.getDownlinkFreq(rx), radioConfig.rxCorrectionHz.toLong(), radioConfig.stepHz.toLong())
                                        check(limits == null || ground in limits) { "Offline RX outside radio range: $ground Hz" }
                                        point
                                    }
                            }
                        }
                        check(records.isNotEmpty()) {"No valid passes to cache"}
                        eph.encode(generation,now,validity,com.rtbishop.look4sat.core.domain.utility.L4sOfflineEphemeris.Station(
                            (observer.latitude*1e7).toInt(),(observer.longitude*1e7).toInt(),observer.altitude.toInt()),records,intervalMs=interval)
                    }
                }
                L4sOfflineSync.upload(imageFactory,{clock.nowMillis()},
                    command={data -> transmitMutex.withLock {
                        check(txController===radio && radio.isConnected && !hasTransmitClaim)
                        radio.offlineEphemerisCommand(data)
                    }},
                    progress={percent -> _state.update {it.copy(offlineSyncProgress=percent)}})
                diagnose("offline-ephemeris","Offline ephemeris upload verified")
            } catch(e: CancellationException) {throw e}
            catch(e: Exception) {failTrackingCommand(e.message ?: "Offline ephemeris sync failed")}
            finally {
                pendingControls.decrementAndGet()
                _state.update {it.copy(offlineSyncProgress=null)}
            }
        }
    }
    @Volatile private var manualOwner = RadioTransmitOwner.NONE
    private val manualEpoch = AtomicLong()
    private val tuningWake = Channel<Unit>(Channel.CONFLATED)
    private val ft4Coordination = Ft4TransmitCoordination { tuningWake.trySend(Unit) }
    override fun reserveFt4TransmitWindow(window: Ft4CatWindow): AutoCloseable = ft4Coordination.reserve(window)
    override fun protectFt4Waveforms(): AutoCloseable = ft4Coordination.protect()
    private val connectionLifecycle = RadioConnectionLifecycle()
    private val transmitMutex = Mutex()
    private val tuningRevision = AtomicLong()
    private val pendingControls = AtomicInteger()
    @Volatile private var activeTxLease: TxLease? = null
    @Volatile private var transmitPreparing = false
    private var pttWatchdogJob: Job? = null
    private var dataModeController: IRadioController? = null
    private var savedAudioState: com.rtbishop.look4sat.core.domain.repository.RadioTransmitAudioSnapshot? = null
    private var dataModeBaseMode: String? = null
    private var dataModeUsesSplit = false
    private var nextLeaseId = 1L
    private val commandLatencyEstimator = RadioCommandLatencyEstimator()
    private val connectionEpoch = AtomicLong()
    private val keyingEpoch = AtomicLong()
    private val activeCommands = AtomicInteger()
    private fun newCommandActor() = RadioCommandActor(appScope, pttGeneration = keyingEpoch) { busy, failure ->
        activeCommands.addAndGet(if (busy) 1 else -1)
        _state.update { current ->
            current.copy(
                commandBusy = activeCommands.get() > 0,
                lastCommandError = failure ?: current.lastCommandError,
                errorMessage = failure ?: current.errorMessage
            )
        }
    }
    private val commandActor = newCommandActor()
    private val receiverActor = newCommandActor()
    private val externalLineActor = newCommandActor()
    private val lineActor get() = if (separateUsbPtt) externalLineActor else commandActor
    private val hasTransmitClaim: Boolean
        get() = transmitPreparing || activeTxLease != null || manualOwner != RadioTransmitOwner.NONE

    override suspend fun applyRadioControlSettings(settings:RadioControlSettings):Boolean=connectionLifecycle.withLock connection@ {
        var reconnectRequired=false
        var wasConnected=false
        val accepted=transmitMutex.withLock edit@ {
            val current = _state.value
            val remote = txController?.remoteState?.value ?: current.remoteRadio
            if (hasTransmitClaim || manualJob?.isActive == true) return@edit false
            val connected = txController?.isConnected == true || rxController?.isConnected == true
            if (connected && (current.pttState in setOf(PttState.ARMING, PttState.ON) ||
                remote?.txSource?.let { it != 0 } == true)) return@edit false
            if (connected && settings.catTransport == RadioControlSettings.TRANSPORT_VOX && current.catTransmitting) return@edit false
            if (connected && settings.catTransport != RadioControlSettings.TRANSPORT_VOX) {
                if (remote?.connected == true && !remote.transmitStateKnown) return@edit false
                if (remote == null) {
                    val readable = listOfNotNull(txController, rxController).distinct()
                        .filter { it.isConnected && it.supportsPttReadback }
                    for (radio in readable) {
                        val transmitting = try { radio.readPttState() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) {
                            diagnose("settings/transmit-status", error.message ?: "PTT readback failed", ControlDiagnosticSeverity.ERROR)
                            null
                        }
                        if (transmitting != false) return@edit false
                    }
                    if (readable.isEmpty() && current.catTransmitting) return@edit false
                }
            }
            // Saving CAT configuration is not a frequency edit. It must not depend on
            // an attached USB device, a closed radio menu or a profile-store ACK.
            val old=settingsRepo.radioControlSettings.value
            wasConnected=connected
            reconnectRequired=old.radioModel!=settings.radioModel || old.catTransport!=settings.catTransport ||
                old.txRadioAddress!=settings.txRadioAddress || old.rxRadioAddress!=settings.rxRadioAddress ||
                old.baudRate!=settings.baudRate || old.civAddress!=settings.civAddress ||
                old.catRts!=settings.catRts || old.catDtr!=settings.catDtr ||
                old.usbFlowControl!=settings.usbFlowControl || old.ptt!=settings.ptt ||
                old.rxEndpoint!=settings.rxEndpoint || old.lanLogin!=settings.lanLogin ||
                old.splitMode!=settings.splitMode || old.duplexMode!=settings.duplexMode || old.tcpProtocol!=settings.tcpProtocol ||
                settings.radioModel==RadioControlSettings.MODEL_VERO_N76 && old.n76BluetoothAudio!=settings.n76BluetoothAudio
            if(reconnectRequired) {
                pendingControls.incrementAndGet()
                manualEpoch.incrementAndGet()
                txController?.invalidatePendingPttOn()
            }
            try { settingsRepo.updateRadioControlSettings(settings) }
            catch(error:Throwable) { if(reconnectRequired)pendingControls.decrementAndGet();throw error }
            true
        }
        if(accepted && reconnectRequired) {
            try { disconnectRadiosLocked() } finally { pendingControls.decrementAndGet() }
            // Applying new USB/CAT settings must not silently strand a live connection.
            // Do not reconnect a radio the operator previously left disconnected.
            if(wasConnected && settings.enabled && settings.catTransport != RadioControlSettings.TRANSPORT_VOX) {
                diagnose("connect/settings-reopen", "Reopening CAT after configuration change")
                connectRadiosLocked()
            }
        }
        accepted
    }

    // ── Connection ──────────────────────────────────────────────────────────

    override suspend fun connectRadios() {
        val settings = settingsRepo.radioControlSettings.value
        diagnose("connect/request", "model=${settings.radioModel} transport=${settings.catTransport} " +
            "enabled=${settings.enabled} split=${settings.splitMode} " +
            "txConfigured=${settings.txRadioAddress.isNotBlank()} rxConfigured=${settings.rxRadioAddress.isNotBlank()}")
        connectionLifecycle.connect(
            onDuplicate = { diagnose("connect/skipped", "Connection attempt already in progress") }
        ) {
            if (!retryPartialConnection()) connectRadiosLocked()
        }
    }

    private var connectedSettings: RadioControlSettings? = null

    private suspend fun retryPartialConnection(whileTracking: Boolean = false): Boolean {
        val state = _state.value
        val leg = state.missingRadio ?: return false
        val settings = settingsRepo.radioControlSettings.value
        if (settings != connectedSettings) return false
        if ((!state.canRetryRadio && !(whileTracking && state.isActive && !state.commandBusy && !state.frequencyEditingLocked)) || hasTransmitClaim) return true
        val radio = (if (leg == MissingRadio.TX) txController else rxController) ?: return false
        val peer = if (leg == MissingRadio.TX) rxController else txController
        if (peer?.isConnected != true) return false
        val plan = RadioLinkPlan.resolve(settings)
        val ok = connectController(radio, leg.name)
        val txOk = txController?.isConnected == true
        val rxOk = rxController?.isConnected == true
        _state.update { it.copy(txConnected = txOk, rxConnected = rxOk,
            physicalConnectionCount = if (plan.sharedCiv && (txOk || rxOk)) 1 else listOf(txOk, rxOk).count { it },
            errorMessage = if (ok) null else "${leg.name} handshake failed") }
        diagnose("connect/retry", "role=$leg connected=$ok shared=${plan.sharedCiv}")
        return true
    }

    private suspend fun connectRadiosLocked() {
        connectedSettings = null
        cancelTrackingAndJoin()
        emergencyPttOff()
        connectionEpoch.incrementAndGet()
        closeUsbPttPort()
        withContext(NonCancellable) {
            for ((leg, controller) in listOf("tx" to txController, "rx" to rxController)) {
                runCatching { controller?.disconnect() }.onFailure { error ->
                    diagnose("disconnect/$leg", error.message ?: "CAT cleanup failed", ControlDiagnosticSeverity.ERROR)
                }
            }
        }
        txController = null
        rxController = null
        remoteMonitorJob?.cancel()
        remoteMonitorJob = null
        nativeBaseOverride = null
        confirmedRadioReference = null
        calculatorTuning = null
        _state.update { it.copy(nominalRxFrequencyHz=null, nominalTxFrequencyHz=null,
            targetRxFrequencyHz=null, targetTxFrequencyHz=null, calculatorLinked=false,
            txTuning=null, rxTuning=null, dualRequired=false,
            txConnected=false,rxConnected=false,physicalConnectionCount=0,remoteRadio=null,
            catTransmitting=false, catTransmitStateKnown=true) }

        val rcSettings = settingsRepo.radioControlSettings.value
        if (rcSettings.catTransport == RadioControlSettings.TRANSPORT_VOX) {
            _state.update { it.copy(errorMessage = null, lastCommandError = null,
                txFrequencyHz = null, rxFrequencyHz = null, txMode = null, rxMode = null,
                splitMode = false, satelliteMode = false, pttState = PttState.OFF,
                transmitOwner = RadioTransmitOwner.NONE) }
            diagnose("connect/vox", "VOX selected; no CAT transport opened")
            return
        }
        val txAddr     = rcSettings.txRadioAddress
        val rxAddr     = rcSettings.rxRadioAddress
        val profile    = radioProfile(rcSettings.radioModel, rcSettings.civAddress)
        val rxSettings = rcSettings.forRxEndpoint()
        val rxProfile = radioProfile(rxSettings.radioModel, rxSettings.civAddress)
        if(rcSettings.radioAudio.networkCat && (!rcSettings.splitMode ||
                rcSettings.radioModel!=RadioControlSettings.MODEL_ICOM_IC705 ||
                rcSettings.radioAudio.backend!=com.rtbishop.look4sat.core.domain.audio.RadioAudioBackend.ICOM_WLAN)) {
            _state.update { it.copy(errorMessage="WLAN CAT requires one IC-705 controller and WLAN audio") }
            return
        }
        if (profile.isN76 && rcSettings.catTransport != RadioControlSettings.TRANSPORT_BLUETOOTH) {
            _state.update { it.copy(errorMessage = "N76 requires Bluetooth") }
            return
        }
        if (profile.isFtx1 && rcSettings.catTransport !in setOf(
                RadioControlSettings.TRANSPORT_USB, RadioControlSettings.TRANSPORT_BLUETOOTH)) {
            _state.update { it.copy(errorMessage = "FTX-1 requires USB or Bluetooth CAT") }
            return
        }
        if (rcSettings.catTransport == RadioControlSettings.TRANSPORT_BLUETOOTH &&
            rcSettings.radioModel !in com.rtbishop.look4sat.core.domain.model.RadioModelCatalog.bluetoothModels) {
            _state.update { it.copy(errorMessage = "Select USB or TCP for this radio") }
            return
        }
        if (profile.isL4s && rcSettings.catTransport != RadioControlSettings.TRANSPORT_USB) {
            _state.update { it.copy(errorMessage = "L4S radios require USB CDC/OTG") }
            return
        }
        if (!RadioLinkPlan.supports(rcSettings.radioModel, rcSettings.catTransport)) {
            _state.update { it.copy(errorMessage = "The configured radio and transport are not supported") }
            return
        }
        connectedCatPttSupported = profile.capabilities.ptt || (profile.isN76 && rcSettings.n76BluetoothAudio)
        val plan = RadioLinkPlan.resolve(rcSettings)
        val isSplit = plan.single
        val sameEndpoint = !isSplit && txAddr.isNotBlank() && txAddr == rxAddr &&
            rcSettings.catTransport == rxSettings.catTransport
        val sharedCiv = plan.sharedCiv
        if (sameEndpoint && !sharedCiv) {
            _state.update { it.copy(txConnected=false, rxConnected=false, physicalConnectionCount=0,
                errorMessage=if (profile.icomVariant == IcomCivVariant.IC820)
                    "IC-820 needs separate TX/RX radios; select single-radio control for one radio"
                else "Dual-radio operation requires separate TX/RX endpoints; select single-radio split when supported") }
            return
        }
        val usesHamlib = rcSettings.catTransport == RadioControlSettings.TRANSPORT_TCP &&
            rcSettings.tcpProtocol == RadioControlSettings.TCP_PROTOCOL_HAMLIB
        val isSatelliteMode = isSplit && !usesHamlib && usesSatelliteLayout(profile, rcSettings)
        diagnose(
            stage = "connect/start",
            message = "model=${profile.model} transport=${rcSettings.catTransport} " +
                "split=$isSplit satellite=$isSatelliteMode"
        )

        Log.i(tag, "connectRadios model=${rcSettings.radioModel} split=$isSplit TX=$txAddr RX=$rxAddr")
        _state.update {
            it.copy(
                splitMode = isSplit,
                dualRequired = plan.dualRequired,
                satelliteMode = isSatelliteMode,
                txConnected = false,
                rxConnected = false,
                physicalConnectionCount = 0,
                pttState = PttState.OFF,
                lastCommandError = null,
                remoteRadio = null,
                transmitOwner = RadioTransmitOwner.NONE
            )
        }

        if (!isSplit && rxAddr.isNotBlank() &&
            !RadioLinkPlan.supports(rxSettings.radioModel, rxSettings.catTransport, receiver = true)) {
            _state.update { it.copy(errorMessage = "RX model requires a compatible transport and standalone role") }
            return
        }
        if (rcSettings.catTransport == RadioControlSettings.TRANSPORT_TCP ||
            (!isSplit && rxSettings.catTransport == RadioControlSettings.TRANSPORT_TCP)) {
            val invalidEndpoint = when {
                rcSettings.catTransport == RadioControlSettings.TRANSPORT_TCP &&
                    txAddr.isNotBlank() && parseRadioTcpEndpoint(txAddr) == null -> "TX" to txAddr
                !isSplit && rxSettings.catTransport == RadioControlSettings.TRANSPORT_TCP &&
                    rxAddr.isNotBlank() && parseRadioTcpEndpoint(rxAddr) == null -> "RX" to rxAddr
                else -> null
            }
            if (invalidEndpoint != null) {
                diagnose(
                    "connect/validation",
                    "invalid ${invalidEndpoint.first} TCP endpoint",
                    ControlDiagnosticSeverity.ERROR
                )
                _state.update {
                    it.copy(
                        errorMessage = "Invalid ${invalidEndpoint.first} TCP endpoint " +
                            "(${invalidEndpoint.second}). Use host:port or [IPv6]:port"
                    )
                }
                return
            }
        }

        if (isSplit) {
            // Single-radio split mode: only TX slot is used
            if (txAddr.isBlank()) {
                _state.update { it.copy(errorMessage = "No radio address configured in Settings") }
                return
            }
            val tx = makeController(profile, txAddr)
            txController = tx
            rxController = null
            _state.update { it.copy(errorMessage = null) }
            val txOk = connectController(tx, "TX")
            if(txOk) _state.value.selectedTransponder?.let { selectProfileContext(tx,it) }
            _state.update {
                it.copy(
                    txConnected = txOk,
                    rxConnected = txOk,
                    physicalConnectionCount = if (txOk) 1 else 0,
                    errorMessage = when {
                        txOk -> null
                        rcSettings.radioAudio.networkCat -> wlanError()?.removePrefix("[audio:LINK_FAILED] ")
                            ?: "IC-705 WLAN: CI-V handshake failed ($txAddr)"
                        else -> "Could not connect to radio ($txAddr)"
                    }
                )
            }
            Log.i(tag, "Icom single-radio mode connected: txOk=$txOk")
        } else {
            if (txAddr.isBlank() && rxAddr.isBlank()) {
                _state.update { it.copy(errorMessage = "No radio addresses configured in Settings") }
                return
            }
            val bus = if (sharedCiv) {
                val transport = transportFactory?.invoke(rcSettings.catTransport, txAddr, rcSettings.baudRate, profile.serialStopBits)
                if (transport == null) {
                    _state.update { it.copy(errorMessage = "Shared CI-V USB transport is unavailable") }
                    return
                }
                SharedCivTransport(transport)
            } else null
            // Different saved selectors can resolve to the same interfaces after USB re-enumeration.
            val usbTx = if (controllerFactory == null && bus == null && plan.dualRequired &&
                plan.tx?.transport == RadioControlSettings.TRANSPORT_USB &&
                plan.rx?.transport == RadioControlSettings.TRANSPORT_USB) {
                transportFactory?.invoke(rcSettings.catTransport, txAddr, rcSettings.baudRate, profile.serialStopBits)
            } else null
            if (usbTx?.sharesUsbPortWith(rxAddr) == true) {
                _state.update { it.copy(errorMessage = "TX and RX use overlapping USB interfaces") }
                return
            }
            val tx = makeController(profile, txAddr, sharedTransport = bus?.endpoint(), resolvedTransport = usbTx)
            val rx = makeController(rxProfile, rxAddr, isTx = false, settings = rxSettings, sharedTransport = bus?.endpoint())
            txController = tx
            rxController = rx
            _state.update { it.copy(errorMessage = null) }
            val txOk = if (txAddr.isNotBlank()) connectController(tx, "TX") else false
            val rxOk = if (rxAddr.isNotBlank()) connectController(rx, "RX") else false
            _state.update {
                it.copy(
                    txConnected = txOk,
                    rxConnected = rxOk,
                    physicalConnectionCount = if (sharedCiv && (txOk || rxOk)) 1
                        else listOf(txOk, rxOk).count { connected -> connected },
                    errorMessage = when {
                        !txOk && !rxOk -> "Could not connect to TX and RX radios"
                        !txOk && txAddr.isNotBlank() -> "Could not connect to TX radio ($txAddr)"
                        !rxOk && rxAddr.isNotBlank() -> "Could not connect to RX radio ($rxAddr)"
                        else           -> null
                    }
                )
            }
            Log.i(tag, "Dual-radio connected: txOk=$txOk rxOk=$rxOk")
        }
        connectedSettings = rcSettings
        txController?.remoteState?.let { remoteFlow ->
            remoteMonitorJob = appScope.launch {
                var previousTxSource = remoteFlow.value.txSource
                var previousSettingsSequence: Int? = null
                var previousProfileGeneration: Long? = null
                var previousRemoteError: String? = null
                var previousMenuOpen=false
                remoteFlow.collect { remote ->
                    val settingsChanged=remote.settingsSequence!=null && remote.settingsSequence!=previousSettingsSequence
                    val matchingContext=_state.value.selectedTransponder?.let { profileKey(remote,it) }==remote.nativeProfileKey
                    val matchingProfile=remote.nativeProfileValid && matchingContext
                    val generationChanged=remote.nativeProfileGeneration!=previousProfileGeneration
                    val adoptReference=generationChanged && remote.nativeSettingsModified && matchingContext &&
                        (previousProfileGeneration!=null || _state.value.selectedTransponder?.let { savedBaseFrequencies(it) }==null) &&
                        pendingControls.get()==0 && _state.value.trackingPhase!=TrackingPhase.INITIALIZING
                    val adoptedBases=if(adoptReference) remote.nativeBaseFrequencies else null
                    if(adoptedBases!=null && (adoptedBases.rxHz!=_state.value.nominalRxFrequencyHz ||
                        adoptedBases.txHz!=_state.value.nominalTxFrequencyHz)) {
                        nativeBaseOverride=adoptedBases;calculatorTuning=null
                    }
                    if(adoptReference) tuningRevision.incrementAndGet()
                    _state.update { current -> current.copy(
                        remoteRadio = remote,
                        txConnected = remote.connected, rxConnected = remote.connected,
                        physicalConnectionCount = if (remote.connected) 1 else 0,
                        txFrequencyHz = remote.txFrequencyHz, rxFrequencyHz = remote.rxFrequencyHz,
                        txMode=remote.txMode,rxMode=remote.rxMode,
                        ctcssTone=if(remote.isN76 && current.isActive) remote.txCtcssHz else if(settingsChanged && pendingControls.get()==0 && current.trackingPhase!=TrackingPhase.INITIALIZING &&
                            (current.isActive || !ctcssExplicit || matchingProfile))
                            (if(!current.isActive && matchingProfile) remote.nativeSavedTxCtcssHz else remote.txCtcssHz) else current.ctcssTone,
                        pttState = if ((!remote.connected || !remote.transmitStateKnown) && remote.txSource != 0) PttState.ERROR
                            else if (remote.txSource != 0) PttState.ON else if (current.pttState == PttState.ERROR) PttState.ERROR else PttState.OFF,
                        lastCommandError = remote.error ?: current.lastCommandError.takeUnless { previousRemoteError != null && it == previousRemoteError },
                        isActive = current.isActive && remote.connected,
                        trackingPhase = if (!remote.connected && current.isActive) TrackingPhase.ERROR else current.trackingPhase,
                        errorMessage = remote.error ?: current.errorMessage.takeUnless { previousRemoteError != null && it == previousRemoteError }
                    ).let { updated -> if(adoptedBases!=null) updated.copy(txBaseFrequencyHz=adoptedBases.txHz,
                        nominalRxFrequencyHz=adoptedBases.rxHz,nominalTxFrequencyHz=adoptedBases.txHz,
                        calculatorLinked=calculatorTuning!=null,referenceDirty=false) else updated } }
                    previousRemoteError = remote.error
                    if (previousTxSource!=0 && remote.txSource==0 && remote.connected) tuningWake.trySend(Unit)
                    previousTxSource=remote.txSource
                    previousSettingsSequence=remote.settingsSequence
                    if(adoptReference || (previousMenuOpen && !remote.nativeMenuOpen)) tuningWake.trySend(Unit)
                    previousMenuOpen=remote.nativeMenuOpen
                    // Do not consume a handset revision while an Android edit owns the transaction.
                    if(adoptReference || !remote.nativeSettingsModified || !matchingContext ||
                        (pendingControls.get()==0 && _state.value.trackingPhase!=TrackingPhase.INITIALIZING))
                        previousProfileGeneration=remote.nativeProfileGeneration
                    if(settingsChanged && matchingProfile && pendingControls.get()==0 && _state.value.trackingPhase!=TrackingPhase.INITIALIZING) ctcssExplicit=true
                    if (!remote.connected && manualOwner != RadioTransmitOwner.NONE) {
                        manualEpoch.incrementAndGet()
                        transmitMutex.withLock { forcePttOffLocked(remote.error ?: "L4S disconnected") }
                    }
                }
            }
        }
        if (profile.icomVariant == IcomCivVariant.IC705) {
            val tx = txController
            val rx = rxController
            remoteMonitorJob = appScope.launch {
                while (isActive && txController === tx && rxController === rx) {
                    val txOk = tx?.isConnected == true
                    val rxOk = if (isSplit) txOk else rx?.isConnected == true
                    _state.update { current ->
                        if (current.txConnected == txOk && current.rxConnected == rxOk) current else current.copy(
                            txConnected = txOk, rxConnected = rxOk,
                            physicalConnectionCount = if (isSplit) (if (txOk) 1 else 0) else listOf(txOk, rxOk).count { it },
                            isActive = current.isActive && (txOk || rxOk),
                            trackingPhase = if (current.isActive && !txOk && !rxOk) TrackingPhase.ERROR else current.trackingPhase,
                            errorMessage = if (!txOk && !rxOk) "IC-705 connection lost" else current.errorMessage
                        )
                    }
                    delay(250L)
                }
            }
        }
        diagnose(
            "connect/result",
            "tx=${_state.value.txConnected} rx=${_state.value.rxConnected} " +
                "physical=${_state.value.physicalConnectionCount}",
            if (_state.value.txConnected || _state.value.rxConnected) {
                ControlDiagnosticSeverity.INFO
            } else {
                ControlDiagnosticSeverity.ERROR
            }
        )
    }

    private fun makeController(
        profile: RadioProfile,
        address: String,
        isTx: Boolean = true,
        settings: RadioControlSettings = settingsRepo.radioControlSettings.value,
        sharedTransport: RadioTransport? = null,
        resolvedTransport: RadioTransport? = null
    ): IRadioController {
        val usesHamlib = settings.catTransport == RadioControlSettings.TRANSPORT_TCP &&
            (settings.tcpProtocol == RadioControlSettings.TCP_PROTOCOL_HAMLIB || profile.isSdr)
        val dedicatedSatelliteMode = !usesHamlib && settings.splitMode && usesSatelliteLayout(profile, settings)
        val injected = controllerFactory?.invoke(profile.isIcom, address)
        val transport = (sharedTransport ?: resolvedTransport ?: if (injected == null && isTx && settings.radioAudio.networkCat &&
                profile.icomVariant == IcomCivVariant.IC705) {
            wlanCatTransportFactory?.invoke()
        } else if (injected == null) {
            transportFactory?.invoke(
                settings.catTransport,
                address,
                settings.baudRate,
                profile.serialStopBits
            )
        } else null)?.let(::TimedRadioTransport)
        // CAT serial control lines are configured on the USB adapter before opening it.
        // L4S uses its own firmware-specific DTR handshake.
        if (settings.catTransport == RadioControlSettings.TRANSPORT_USB && !profile.isL4s &&
            (sharedTransport == null || isTx)) {
            transport?.setCatSerialControlLines(settings.catRts, settings.catDtr)
            transport?.setUsbFlowControl(settings.usbFlowControl)
        }
        if (isTx && settings.pttMethod == RadioPttMethod.USB_CAT &&
            settings.catTransport == RadioControlSettings.TRANSPORT_USB && !profile.isL4s &&
            transport?.reserveUsbPtt(settings.ptt.line, settings.ptt.activeHigh) == true) {
            usbPttTransport = transport
        }
        val controller = injected ?: if (profile.isN76) {
            N76Controller(transport ?: BluetoothSppRadioTransport(bluetoothManager, address, diagnostics), appScope, diagnostics,
                audio = if (settings.n76BluetoothAudio) n76AudioFactory?.invoke(address) else null,
                options = { settingsRepo.radioControlSettings.value.n76Options }, recorder = n76RecordingFactory?.invoke())
        } else if (profile.isL4s) {
            L4sController(checkNotNull(transport) { "L4S USB transport is unavailable" }, appScope, diagnostics=diagnostics, utcNow=clock::nowMillis,
                tuningStepHz={settingsRepo.radioControlSettings.value.l4sDopplerStepHz},
                correctionStepHz={settingsRepo.radioControlSettings.value.l4sCorrectionEditStepHz})
        } else if (!usesHamlib && (profile.isFtx1 || profile.isFt991)) {
            Ftx1Controller(checkNotNull(transport) { "Yaesu CAT transport is unavailable" }, diagnostics, ft991 = profile.isFt991)
        } else if (!usesHamlib && profile.isFt847) {
            Ft847Controller(checkNotNull(transport) { "FT-847 CAT transport is unavailable" }, dedicatedSatelliteMode)
        } else if (!usesHamlib && profile.kenwood != null) {
            KenwoodController(checkNotNull(transport) { "Kenwood CAT transport is unavailable" },
                checkNotNull(profile.kenwood), dedicatedSatelliteMode,
                useLanLogin = settings.catTransport == RadioControlSettings.TRANSPORT_TCP &&
                    settings.tcpProtocol == RadioControlSettings.TCP_PROTOCOL_KENWOOD_LAN,
                login = settings.lanLogin)
        } else if (!usesHamlib && profile.isFlex) {
            FlexRadioController(checkNotNull(transport) { "SmartSDR TCP transport is unavailable" })
        } else if (usesHamlib) {
            HamlibRigctldController(
                endpoint = address,
                transport = checkNotNull(transport),
                pttReadbackSupported = isTx && profile.capabilities.ptt,
                receiveOnly = profile.isSdr,
                supportsFrequencyControl = !profile.isSdr || settings.rxEndpoint?.allowFrequencyWrites != false
            )
        } else if (profile.isIcom) {
            if (transport == null) {
                Ic705Controller(
                    bluetoothManager = checkNotNull(bluetoothManager),
                    deviceAddress = address,
                    civAddress = checkNotNull(profile.civAddress),
                    variant = checkNotNull(profile.icomVariant),
                    dedicatedSatelliteMode = dedicatedSatelliteMode,
                    diagnostics = diagnostics,
                    sharedBus = sharedTransport != null
                )
            } else {
                Ic705Controller(
                    bluetoothManager = null,
                    deviceAddress = address,
                    civAddress = checkNotNull(profile.civAddress),
                    transport = transport,
                    variant = checkNotNull(profile.icomVariant),
                    dedicatedSatelliteMode = dedicatedSatelliteMode,
                    diagnostics = diagnostics,
                    sharedBus = sharedTransport != null
                )
            }
        } else {
            if (transport == null) {
                Ft817Controller(
                    bluetoothManager = checkNotNull(bluetoothManager),
                    deviceAddress = address,
                    variant = checkNotNull(profile.yaesuVariant),
                    diagnostics = diagnostics
                )
            } else {
                Ft817Controller(
                    bluetoothManager = null,
                    deviceAddress = address,
                    transport = transport,
                    variant = checkNotNull(profile.yaesuVariant),
                    diagnostics = diagnostics
                )
            }
        }
        val epoch = connectionEpoch.get()
        val actor = if (isTx || sharedTransport != null) commandActor else receiverActor
        return SerialRadioController(controller, actor) { connectionEpoch.get() == epoch }
    }

    private fun usesSatelliteLayout(profile: RadioProfile, settings: RadioControlSettings): Boolean =
        profile.icomVariant == IcomCivVariant.IC821 || profile.isFt847 || profile.isFlex ||
            profile.kenwood in setOf(KenwoodModel.TS_2000, KenwoodModel.TS_790) ||
            profile.supportsSatelliteMode && settings.duplexMode == RadioControlSettings.DUPLEX_MODE_SATELLITE

    private suspend fun connectController(controller: IRadioController, leg: String): Boolean = try {
        controller.connect()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        diagnose("connect/$leg", error.message ?: "CAT handshake failed", ControlDiagnosticSeverity.ERROR)
        withContext(NonCancellable) { runCatching { controller.disconnect() } }
        false
    }

    override suspend fun disconnectRadios(): Unit = connectionLifecycle.withLock {
        disconnectRadiosLocked()
    }

    private suspend fun disconnectRadiosLocked() {
        connectedSettings = null
        diagnose("disconnect/start", "disconnect requested")
        offlineSyncJob?.cancelAndJoin();offlineSyncJob=null
        macroSyncJob?.cancelAndJoin();macroSyncJob=null
        cancelTrackingAndJoin()
        emergencyPttOff()
        val pttStateAfterRelease = _state.value.pttState
        connectionEpoch.incrementAndGet()
        closeUsbPttPort()
        withContext(NonCancellable) {
            for ((leg, controller) in listOf("tx" to txController, "rx" to rxController)) {
                runCatching { controller?.disconnect() }.onFailure { error ->
                    diagnose("disconnect/$leg", error.message ?: "CAT cleanup failed", ControlDiagnosticSeverity.ERROR)
                }
            }
        }
        txController = null
        rxController = null
        remoteMonitorJob?.cancel()
        remoteMonitorJob = null
        _state.update {
            it.copy(
                txConnected = false,
                rxConnected = false,
                isActive = false,
                trackingPhase = TrackingPhase.IDLE,
                pttState = pttStateAfterRelease,
                txTuning = null, rxTuning = null, dualRequired = false,
                commandBusy = false,
                txLeaseId = null,
                satelliteMode = false,
                physicalConnectionCount = 0,
                remoteRadio=null,catTransmitting=false,catTransmitStateKnown=true,
                nominalRxFrequencyHz=null,nominalTxFrequencyHz=null,targetRxFrequencyHz=null,targetTxFrequencyHz=null,
                calculatorLinked=false
            )
        }
        confirmedRadioReference=null
        _state.value.selectedTransponder?.let {updateSelectedTransponder(it,controlDownlinkMode(it,controlUplinkMode(it)))}
        diagnose("disconnect/result", "radio controllers disconnected")
    }

    private suspend fun closeUsbPttPort() = withContext(NonCancellable) {
        val port = usbPttTransport
        try {
            if (separateUsbPtt && port != null) externalLineActor.execute { port.disconnect() }
        } finally {
            usbPttTransport = null
            separateUsbPtt = false
        }
    }

    // ── Digital transmit lease ──────────────────────────────────────────────

    override suspend fun probe(): com.rtbishop.look4sat.core.domain.maintenance.RadioProbe =
        transmitMutex.withLock {
            val controller = rxController?.takeIf { it.isConnected } ?: txController?.takeIf { it.isConnected }
                ?: return@withLock com.rtbishop.look4sat.core.domain.maintenance.RadioProbe(false)
            // Use the existing serialized controller. No VFO selection, tuning or mode writes.
            val working = controller.readFrequencyAndMode()
            val pttController = txController?.takeIf { it.isConnected }
            val txWorking = if (pttController === controller) working else pttController?.readFrequencyAndMode()
            com.rtbishop.look4sat.core.domain.maintenance.RadioProbe(
                connected = controller.isConnected,
                frequencyHz = working?.first,
                mode = working?.second,
                pttSupported = pttController?.supportsPttReadback == true,
                transmitting = if (pttController?.supportsPttReadback == true) pttController.readPttState() else null,
                // Some controllers select the other VFO to read it. A normal check must not do that.
                txFrequencyHz = if (_state.value.splitMode) _state.value.txFrequencyHz else txWorking?.first,
                txMode = _state.value.txMode ?: txWorking?.second
            )
        }

    override suspend fun beginTransmit(request: TxRequest): TxLease {
        val window = request.ft4CatWindow ?: return prepareTransmit(request)
        if (settingsRepo.radioControlSettings.value.catTransport == RadioControlSettings.TRANSPORT_VOX) {
            return prepareTransmit(request)
        }
        val budget = Ft4CatBudget(window, clock)
        return withContext(budget) { prepareTransmit(request) }
    }

    private data class RadioSample(
        val position: com.rtbishop.look4sat.core.domain.predict.OrbitalPos,
        val current: () -> Boolean
    )

    private suspend fun sampleForTransmit(time: Long): RadioSample {
        val before = _state.value
        val pass = checkNotNull(before.currentPass) { "No satellite pass is selected" }
        val epoch = connectionEpoch.get()
        val revision = tuningRevision.get()
        val cancellation = manualEpoch.get()
        val observer = settingsRepo.stationPosition.value
        val start = clock.snapshot()
        val position = satelliteRepo.getPosition(pass.orbitalObject, observer, time)
        return RadioSample(position) {
            val now = clock.snapshot()
            val elapsed = (now.monotonicNanos - start.monotonicNanos) / 1_000_000L
            val state = _state.value
            elapsed >= 0 && kotlin.math.abs(now.utcMillis - start.utcMillis - elapsed) <= 250L &&
                epoch == connectionEpoch.get() && revision == tuningRevision.get() &&
                cancellation == manualEpoch.get() && settingsRepo.stationPosition.value == observer &&
                state.currentPass == pass && state.selectedTransponder == before.selectedTransponder
        }
    }

    private suspend fun prepareTransmit(request: TxRequest): TxLease {
        val midpoint = Math.addExact(request.waveformStartUtcMillis, request.waveformDurationMillis / 2L)
        val control = settingsRepo.radioControlSettings.value
        val sample = if (request.mode == com.rtbishop.look4sat.core.domain.ft4.DigitalTransmitMode.DIAGNOSTIC ||
            control.catTransport == RadioControlSettings.TRANSPORT_VOX || _state.value.currentPass == null) null
            else sampleForTransmit(midpoint)
        return transmitMutex.withLock {
            check(control == settingsRepo.radioControlSettings.value && sample?.current?.invoke() != false) {
                "Radio context changed during orbit calculation"
            }
            prepareTransmitLocked(request, midpoint, sample)
        }
    }

    private suspend fun prepareTransmitLocked(request: TxRequest, midpoint: Long, sample: RadioSample?): TxLease {
        val catBudget = currentCoroutineContext()[Ft4CatBudget]
        check(catBudget == null || catBudget.remainingMillis() > 0) { "FT4 pre-tune window was missed" }
        val startedNanos = System.nanoTime()
        require(request.waveformDurationMillis in 1L..request.mode.maximumWaveformMillis) {
            "Invalid ${request.mode} waveform duration"
        }
        require(request.maximumPttMillis >= request.waveformDurationMillis) {
            "PTT watchdog is shorter than the waveform"
        }
        check(!hasTransmitClaim) { "Another transmit lease is active" }
        check(settingsRepo.radioControlSettings.value.pttMethod != RadioPttMethod.RECEIVE_ONLY) { "PTT is disabled" }
        val preparationEpoch = manualEpoch.incrementAndGet()
        if (request.mode == com.rtbishop.look4sat.core.domain.ft4.DigitalTransmitMode.DIAGNOSTIC) {
            return beginDiagnosticTransmit(request)
        }
        if (settingsRepo.radioControlSettings.value.catTransport == RadioControlSettings.TRANSPORT_VOX) {
            check(settingsRepo.radioControlSettings.value.pttMethod == RadioPttMethod.VOX) { "PTT is disabled" }
            return beginVoxTransmit(request)
        }
        val control = settingsRepo.radioControlSettings.value
        val linePtt = control.pttMethod in setOf(RadioPttMethod.USB_CAT, RadioPttMethod.USB_SEPARATE)
        val vox = control.pttMethod == RadioPttMethod.VOX
        check(control.pttMethod != RadioPttMethod.RECEIVE_ONLY) { "PTT is disabled" }
        if (!linePtt && !vox) {
            check(radioProfile(control.radioModel).capabilities.ptt) {
                "This radio does not support CAT PTT; use an external PTT interface or VOX"
            }
        }
        if (linePtt) check(prepareUsbPtt(control)) { "USB PTT port is unavailable or overlaps CAT" }
        val safetyGeneration = txController?.pttSafetyGeneration()
        check(preparationEpoch == manualEpoch.get() && pendingControls.get() == 0) { "Radio settings are changing" }
        transmitPreparing = true
        _state.update { it.copy(commandBusy=true, transmitPreparing=true) }
        return try {
            val current = _state.value
            val pass = checkNotNull(current.currentPass) { "No satellite pass is selected" }
            val transponder = checkNotNull(current.selectedTransponder) { "No transponder is selected" }
            check(current.isActive && current.trackingPhase == TrackingPhase.READY) { "Satellite tracking is not ready" }
            check(current.pttState == PttState.OFF) { "PTT OFF has not been confirmed" }
            check(current.modeWarning == null && current.rangeWarning == null) { "CAT mode or frequency not confirmed" }
            val txMode = current.txMode?.removeSuffix("-D")
            val rxMode = current.rxMode?.removeSuffix("-D")
            check(txMode in setOf("USB", "LSB") && rxMode in setOf("USB", "LSB")) {
                "${request.mode} requires confirmed USB/LSB modes"
            }
            check(TransponderMapper.mapUplinkModeToDownlinkMode(checkNotNull(txMode), transponder.isInverted) == rxMode) {
                "${request.mode} sidebands do not match transponder inversion"
            }
            if (request.automatic) {
                check(current.trackingPhase == TrackingPhase.READY) { "Satellite tracking is not ready" }
                validateAutomaticWindow(request, pass)
            }
            check(pass.catNum == request.expectedSatelliteCatalogNumber) { "Satellite context changed" }
            check(transponder.uuid == request.expectedTransponderUuid) { "Transponder context changed" }
            var nominal = current.txBaseFrequencyHz ?: transponder.uplinkCenterFrequency()
            checkNotNull(nominal) { "The selected transponder has no uplink frequency" }
            val position = checkNotNull(sample).position
            if (request.automatic) validateOrbitPosition(position)
            val calculatorPair = calculatorTuning?.frequencies(transponder, position,
                DopplerFrequencyCalculator.parseOffsetHz(settingsRepo.getSatelliteOffset(pass.catNum)))
            if (calculatorPair != null) nominal = calculatorPair.nominalTxHz
            val controller = checkNotNull(txController) { "TX radio is not connected" }
            check(controller.isConnected) { "TX radio is not connected" }
            check(!current.dualRequired || rxController?.isConnected == true) { "RX radio is not connected" }
            check(refreshCatTransmitState()) { "CAT transmit state is unknown or the radio is transmitting" }
            val audioSettings=settingsRepo.radioControlSettings.value
            if(audioSettings.radioModel==RadioControlSettings.MODEL_ICOM_IC705 &&
                audioSettings.radioAudio.backend!=com.rtbishop.look4sat.core.domain.audio.RadioAudioBackend.UNCONFIGURED) {
                savedAudioState=checkNotNull(controller.captureAudioState(current.splitMode)) { "Cannot read the original radio audio settings" }
                dataModeController=controller
                dataModeBaseMode=txMode
            }

            val split = current.splitMode
            val receiverModel = if (split) control.radioModel else control.forRxEndpoint().radioModel
            fun matches(radio: IRadioController, model: String, target: Long, observed: Long?, receive: Boolean = false,
                        acknowledged: Boolean = true): Boolean {
                val result = RadioTuning.evaluate(model, radio.quantizeTrackingFrequency(target), observed, acknowledged)
                _state.update { if (receive) it.copy(rxTuning = result, rxFrequencyHz = result.observedHz)
                    else it.copy(txTuning = result, txFrequencyHz = result.observedHz) }
                return result.confirmed
            }
            val rxBase = current.nominalRxFrequencyHz ?: nativeBaseOverride?.rxHz ?:
                TransponderMapper.mapUplinkToDownlink(nominal, transponder) ?: transponder.downlinkLow
            val targets = position.frequencyPlan.targets(nominal, rxBase, calculatorPair)
            val requestedFrequency = checkNotNull(targets.txHz)
            check(reachable(controller, control.radioModel, requestedFrequency, false)) { "TX outside radio range" }
            val requestedRx = targets.rxHz
            val receiver = if (split) controller else rxController?.takeIf { it.isConnected }
            if (targets.rxHz != null) check(reachable(receiver, receiverModel, checkNotNull(targets.rxHz), true)) { "RX outside radio range" }
            val tuneRx = catBudget != null && requestedRx != null && receiver?.supportsFrequencyControl == true
            // A failed or cancelled transaction must not inherit confirmation from the previous slot.
            val pendingTx = RadioTuning(controller.quantizeTrackingFrequency(requestedFrequency), null, TuningEvidence.UNKNOWN)
            val pendingRx = if (split && requestedRx != null)
                RadioTuning(controller.quantizeTrackingFrequency(requestedRx), null, TuningEvidence.UNKNOWN)
            else null
            _state.update { it.copy(txTuning = pendingTx, txFrequencyHz = null,
                rxTuning = pendingRx ?: it.rxTuning, rxFrequencyHz = if (pendingRx == null) it.rxFrequencyHz else null) }
            val nativePair = split && controller.supportsAtomicPair && requestedRx != null &&
                (control.radioModel == RadioControlSettings.MODEL_ICOM_IC820 ||
                    control.radioModel == RadioControlSettings.MODEL_ICOM_IC910 ||
                    control.radioModel == RadioControlSettings.MODEL_ICOM_IC9700 ||
                    control.radioModel == RadioControlSettings.MODEL_ICOM_IC9100 ||
                    control.radioModel == RadioControlSettings.MODEL_YAESU_FT817)
            val verifiedPair = if (nativePair && catBudget != null) {
                controller.tuneAndReadTrackingFrequencies(checkNotNull(requestedRx), requestedFrequency, rxMode, txMode)
                    ?: throw Ft4CatWindowExpired()
            } else null
            val frequencySet = if (nativePair) {
                if (catBudget != null) verifiedPair != null
                else if (control.radioModel == RadioControlSettings.MODEL_ICOM_IC820)
                    controller.tuneAndReadTrackingFrequencies(checkNotNull(requestedRx), requestedFrequency) != null
                else controller.setTrackingFrequencies(checkNotNull(requestedRx), requestedFrequency) == FrequencyPairResult.APPLIED
            } else if (split) {
                controller.setTxVfoFrequency(requestedFrequency)
            } else {
                controller.setFrequency(requestedFrequency)
            }
            if (!frequencySet) {
                if (!split && controller.isConnected) {
                    matches(controller, control.radioModel, requestedFrequency, controller.readFrequencyAndMode()?.first,
                        acknowledged = false)
                }
                error("TX frequency command was not acknowledged")
            }
            if (tuneRx && requestedRx != null && !nativePair && receiver != null) {
                if (!split) {
                    val pending = RadioTuning(receiver.quantizeTrackingFrequency(requestedRx), null, TuningEvidence.UNKNOWN)
                    _state.update { it.copy(rxTuning = pending, rxFrequencyHz = null) }
                }
                val applied = if (split) receiver.setWorkingFrequency(requestedRx) else receiver.setFrequency(requestedRx)
                if (!applied) {
                    if (!split) {
                        matches(controller, control.radioModel, requestedFrequency, controller.readFrequencyAndMode()?.first)
                        if (receiver.isConnected) matches(receiver, receiverModel, requestedRx,
                            receiver.readFrequencyAndMode()?.first, receive = true, acknowledged = false)
                    }
                    error("RX frequency command was not acknowledged")
                }
            }
            val effectiveFrequency = if (split) {
                if (verifiedPair == null) {
                    val modesConfirmed = if (catBudget == null) controller.setSplitModes(rxMode, txMode)
                    else controller.prepareSplitModes(checkNotNull(rxMode), checkNotNull(txMode))
                    check(modesConfirmed) { "Duplex mode readback did not match" }
                }
                val rxConfirmed = if (requestedRx != null && catBudget != null) {
                    val actualRx = if (verifiedPair != null) verifiedPair.rxHz else controller.readWorkingFrequency()
                    matches(controller, receiverModel, requestedRx, actualRx, receive = true)
                } else true
                val actualTx = if (verifiedPair != null) verifiedPair.txHz else controller.readTxVfoFrequency()
                val txConfirmed = matches(controller, control.radioModel, requestedFrequency, actualTx)
                check(rxConfirmed) { "RX frequency changed during mode verification" }
                check(txConfirmed) { "TX frequency readback did not match" }
                checkNotNull(actualTx)
            } else {
                val initial = if (catBudget != null) controller.readFrequencyAndMode() else null
                val readback = if (initial != null && initial.second == txMode) initial else {
                    if (!controller.setMode(checkNotNull(txMode))) {
                        matches(controller, control.radioModel, requestedFrequency, controller.readFrequencyAndMode()?.first)
                        error("TX mode command was not acknowledged")
                    }
                    controller.readFrequencyAndMode()
                }
                val txConfirmed = matches(controller, control.radioModel, requestedFrequency, readback?.first)
                check(readback?.second == txMode) { "TX mode readback did not match" }
                if (receiver != null) {
                    val initialRx = if (catBudget != null) receiver.readFrequencyAndMode() else null
                    val readbackRx = if (initialRx != null && initialRx.second == rxMode) initialRx else {
                        if (receiver.supportsFrequencyControl) {
                            check(receiver.setMode(checkNotNull(rxMode))) { "RX mode command was not acknowledged" }
                        }
                        receiver.readFrequencyAndMode()
                    }
                    if (tuneRx && requestedRx != null) {
                        check(matches(receiver, receiverModel, requestedRx, readbackRx?.first, receive = true)) { "RX frequency readback did not match" }
                    }
                    check(readbackRx != null && readbackRx.second == rxMode) { "RX mode readback did not match" }
                }
                check(txConfirmed) { "TX frequency readback did not match" }
                readback.first
            }
            val profile = radioProfile(settingsRepo.radioControlSettings.value.radioModel)
            if (profile.capabilities.dataMode) {
                dataModeController = controller
                dataModeBaseMode = txMode
                dataModeUsesSplit = split
                val dataModeEnabled = if (split) {
                    controller.setTxDataMode(enabled = true, baseMode = checkNotNull(txMode))
                } else {
                    controller.setDataMode(enabled = true, baseMode = checkNotNull(txMode))
                }
                check(dataModeEnabled) { "TX DATA mode was not acknowledged" }
                if(savedAudioState!=null) check(controller.setAudioInput(
                    audioSettings.radioAudio.backend==com.rtbishop.look4sat.core.domain.audio.RadioAudioBackend.ICOM_WLAN)) {
                    "Radio modulation input was not confirmed"
                }
                diagnose("transmit/data", "DATA mode enabled split=$split")
            }
            check(catBudget == null || catBudget.remainingMillis() > 0) { "FT4 CAT preparation overran the window" }
            check(preparationEpoch == manualEpoch.get() && pendingControls.get() == 0 &&
                controller.pttSafetyGeneration() == safetyGeneration &&
                _state.value.isActive && _state.value.currentPass == pass &&
                _state.value.selectedTransponder == transponder) { "Radio context changed during transmit preparation" }

            val lease = TxLease(
                id = nextLeaseId++,
                sessionGeneration = request.sessionGeneration,
                effectiveTxFrequencyHz = effectiveFrequency,
                txDopplerCorrectionHz = effectiveFrequency - nominal,
                waveformStartUtcMillis = request.waveformStartUtcMillis,
                waveformMidpointUtcMillis = midpoint,
                waveformDurationMillis = request.waveformDurationMillis,
                maximumPttMillis = request.maximumPttMillis.coerceAtMost(request.mode.maximumPttMillis),
                expectedSatelliteCatalogNumber = request.expectedSatelliteCatalogNumber,
                expectedTransponderUuid = request.expectedTransponderUuid,
                pttSafetyGeneration = checkNotNull(safetyGeneration),
                automatic = request.automatic,
                usesVox = vox,
                usbPtt = linePtt,
                voxReleaseMillis = if (vox) control.ptt.voxReleaseMillis else 0L,
                keyingDeadlineNanos = request.keyingDeadlineNanos
            )
            activeTxLease = lease
            diagnose("transmit/prepared", "lease=${lease.id} midpoint=${lease.waveformMidpointUtcMillis}")
            _state.update {
                it.copy(
                    pttState = PttState.OFF,
                    txLeaseId = lease.id,
                    txLeaseGeneration = lease.sessionGeneration,
                    externalPtt = control.pttMethod.takeUnless { method -> method == RadioPttMethod.CAT },
                    txFrequencyHz = effectiveFrequency,
                    nominalTxFrequencyHz = nominal,
                    txDopplerCorrectionHz = lease.txDopplerCorrectionHz,
                    lastCommandError = null
                )
            }
            lease
        } catch (error: Throwable) {
            withContext(NonCancellable + Ft4CatBudget.cleanup) { restoreDataModeLocked() }
            if (error is Ft4CatWindowExpired || catBudget?.remainingMillis() == 0L) {
                diagnose("transmit/ft4-window", "Pre-tune window missed; no PTT ON was issued")
                _state.update { it.copy(lastCommandError = "FT4 pre-tune window was missed") }
            } else {
                updateCommandFailure(error)
            }
            throw error
        } finally {
            commandLatencyEstimator.record((System.nanoTime() - startedNanos) / 1_000_000L)
            transmitPreparing = false
            _state.update { it.copy(transmitPreparing=false) }
            tuningRevision.incrementAndGet()
            updateCommandState(busy = false)
        }
    }

    private suspend fun prepareUsbPtt(settings: RadioControlSettings): Boolean {
        if (usbPttTransport?.isConnected == true) return true
        if (settings.pttMethod != RadioPttMethod.USB_SEPARATE) return false
        val endpoint = parseUsbSerialSelector(settings.ptt.usbAddress) ?: return false
        val receiver = settings.forRxEndpoint()
        val catPorts = listOfNotNull(
            settings.txRadioAddress.takeIf { settings.catTransport == RadioControlSettings.TRANSPORT_USB },
            settings.rxRadioAddress.takeIf {
                !_state.value.splitMode && receiver.catTransport == RadioControlSettings.TRANSPORT_USB
            }
        )
        val port = usbPttTransport ?: transportFactory?.invoke(
            RadioControlSettings.TRANSPORT_USB, settings.ptt.usbAddress, 9_600, 1
        ) ?: return false
        if (catPorts.any { address -> port.sharesUsbPortWith(address) ||
                parseUsbSerialSelector(address)?.let { usbSelectorsOverlap(it, endpoint) } == true }) return false
        if (!port.reserveUsbPtt(settings.ptt.line, settings.ptt.activeHigh)) return false
        if (!externalLineActor.execute { port.connect() }) return false
        usbPttTransport = port
        separateUsbPtt = true
        return true
    }

    private suspend fun beginDiagnosticTransmit(request: TxRequest): TxLease {
        check(!request.automatic && pendingControls.get() == 0) { "Radio settings are changing" }
        val current = _state.value
        check(current.pttState == PttState.OFF && !current.catTransmitting) { "Radio is already transmitting" }
        val control = settingsRepo.radioControlSettings.value
        val vox = control.pttMethod == RadioPttMethod.VOX
        val noCatVox = vox && control.catTransport == RadioControlSettings.TRANSPORT_VOX
        val linePtt = control.pttMethod in setOf(RadioPttMethod.USB_CAT, RadioPttMethod.USB_SEPARATE)
        check(!vox || request.diagnosticAudio) { "VOX requires an audio test" }
        val controller = txController
        if (!noCatVox) {
            check(controller?.isConnected == true) { "TX radio is not connected" }
            if (!vox && !linePtt) check(connectedCatPttSupported) { "CAT PTT is not supported" }
            if (linePtt) check(prepareUsbPtt(control)) { "USB PTT port is unavailable or overlaps CAT" }
            check(refreshCatTransmitState()) { "CAT transmit state is unknown or the radio is transmitting" }
        }
        val frequency = if (noCatVox) 0L
            else if (current.splitMode) checkNotNull(controller).readTxVfoFrequency()
            else checkNotNull(controller).readFrequencyAndMode()?.first
        check(frequency != null) { "TX frequency readback is unavailable" }
        transmitPreparing = true
        _state.update { it.copy(transmitPreparing = true) }
        try {
            if (request.diagnosticAudio && controller != null &&
                settingsRepo.radioControlSettings.value.radioModel == RadioControlSettings.MODEL_ICOM_IC705) {
                savedAudioState = checkNotNull(controller.captureAudioState(current.splitMode)) {
                    "Cannot read the original radio audio settings"
                }
                dataModeController = controller
                dataModeBaseMode = checkNotNull(current.txMode) { "TX mode is unknown" }
                dataModeUsesSplit = current.splitMode
                check(controller.setAudioInput(settingsRepo.radioControlSettings.value.radioAudio.backend ==
                    com.rtbishop.look4sat.core.domain.audio.RadioAudioBackend.ICOM_WLAN)) {
                    "Radio modulation input was not confirmed"
                }
            }
            val lease = TxLease(
                nextLeaseId++, request.sessionGeneration, frequency, 0,
                request.waveformStartUtcMillis, request.waveformStartUtcMillis + 500, 1000, 5000,
                current.currentPass?.catNum ?: 0, current.selectedTransponder?.uuid.orEmpty(),
                controller?.pttSafetyGeneration() ?: 0, false, usesVox = vox, diagnostic = true, usbPtt = linePtt,
                voxReleaseMillis = if (vox) control.ptt.voxReleaseMillis else 0L
            )
            activeTxLease = lease
            _state.update { it.copy(txLeaseId = lease.id, txLeaseGeneration = lease.sessionGeneration,
                externalPtt = control.pttMethod.takeUnless { method -> method == RadioPttMethod.CAT }) }
            diagnose("selfcheck/prepare", "lease=${lease.id} audio=${request.diagnosticAudio}")
            return lease
        } catch (error: Throwable) {
            withContext(NonCancellable) { restoreDataModeLocked() }
            throw error
        } finally {
            transmitPreparing = false
            _state.update { it.copy(transmitPreparing = false) }
        }
    }

    private val temporaryModes = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun modes(radio: SatRadio) = temporaryModes[radio.uuid] ?: settingsRepo.catModes(radio.uuid)

    override fun overrideCatModes(uuid: String, modes: String, remember: Boolean) {
        changeRadioSettings {
            val current = _state.value
            val radio = current.selectedTransponder?.takeIf { it.uuid == uuid } ?: return@changeRadioSettings
            if (current.frequencyEditingLocked || hasTransmitClaim) return@changeRadioSettings
            if (remember) {
                settingsRepo.saveCatModes(uuid, modes)
                temporaryModes.remove(uuid)
            } else temporaryModes[uuid] = modes
            if (current.isActive && current.currentPass != null) {
                startTrackingAccepted(checkNotNull(current.currentPass), radio, current.txBaseFrequencyHz)
            } else configureTransponder(radio)
        }
    }

    private fun controlUplinkMode(transponder: SatRadio): String? {
        val config = settingsRepo.radioControlSettings.value
        val option = modes(transponder).substringAfter('|', "")
        if (config.radioModel == RadioControlSettings.MODEL_VERO_N76) return "FM"
        if (transponder.uplinkLow == null || option == "HOLD") return null
        if (option.isEmpty()) nativeProfileMode(transponder)?.let { return when(it) {0->"FM";3->"NFM";else->"CW"} }
        val mode = TrackingPolicy.resolve(option.ifEmpty { transponder.uplinkMode }, config.radioModel,
            transponder.catnum, transponder.info) ?: if (option.isEmpty() && transponder.uplinkMode.isNullOrBlank())
            TrackingPolicy.resolve(transponder.downlinkMode, config.radioModel, transponder.catnum, transponder.info)?.let {
                TransponderMapper.mapUplinkModeToDownlinkMode(it, transponder.isInverted)
            } else null
        return if (radioProfile(config.radioModel).isL4s && mode in setOf("USB","LSB","CW")) "CW" else mode
    }

    private fun controlDownlinkMode(transponder: SatRadio, txMode: String?): String? {
        val config = settingsRepo.radioControlSettings.value
        val model = if (_state.value.splitMode || config.splitMode) config.radioModel else config.forRxEndpoint().radioModel
        val option = modes(transponder).substringBefore('|')
        if (option == "HOLD") return null
        if (model == RadioControlSettings.MODEL_VERO_N76) return "FM"
        if (option.isEmpty()) {
            when (nativeProfileMode(transponder)) {
                3 -> return "NFM"
                2 -> return "USB"
                1 -> return "CW"
            }
            if (radioProfile(model).isL4s && txMode == "CW") return "USB"
        }
        val raw = option.ifEmpty { transponder.downlinkMode }
        if (raw.isNullOrBlank()) return txMode?.let {
            TransponderMapper.mapUplinkModeToDownlinkMode(it, transponder.isInverted)
        }
        return TrackingPolicy.resolve(raw, model, transponder.catnum, transponder.info)
    }

    private fun reachable(radio: IRadioController?, model: String, hz: Long, rx: Boolean): Boolean {
        val range = radio?.remoteState?.value?.capabilities?.takeIf { rx && it.maximumRxHz > 0 }
            ?.let { it.minimumRxHz..it.maximumRxHz }
        if (!TrackingPolicy.accepts(model, hz, rx, range)) return false
        val target = try { trackingTarget(radio, hz, rx) } catch (_: IllegalArgumentException) { null }
            catch (_: ArithmeticException) { null }
        return target != null && TrackingPolicy.accepts(model, target, rx, range)
    }

    private suspend fun catAttempt(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (error: CancellationException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (error: Exception) {
        diagnose("tracking/command", error.message ?: error.javaClass.simpleName, ControlDiagnosticSeverity.ERROR)
        false
    }

    private fun warnMode(message: String) {
        _state.update { it.copy(modeWarning = message) }
        diagnose("tracking/mode", message)
    }

    private suspend fun prepareRemotePair(controller: IRadioController, sample: RadioSample) {
        val current = _state.value
        check(current.isActive && current.trackingPhase == TrackingPhase.READY) { "Start satellite tracking first" }
        val pass = checkNotNull(current.currentPass)
        check(clock.nowMillis() < pass.losTime) { "Satellite pass reached LOS" }
        val transponder = checkNotNull(current.selectedTransponder)
        val base = checkNotNull(if(nativeBaseOverride!=null)nativeBaseOverride?.txHz else current.txBaseFrequencyHz ?: transponder.uplinkCenterFrequency()) { "No uplink frequency" }
        check(sample.current()) { "Radio context changed during orbit calculation" }
        val position = sample.position
        val offset = if (DopplerFrequencyCalculator.isLinearTransponder(transponder)) {
            DopplerFrequencyCalculator.parseOffsetHz(settingsRepo.getSatelliteOffset(pass.catNum))
        } else 0L
        val nominalRx = nativeBaseOverride?.rxHz ?: (checkNotNull(TransponderMapper.mapUplinkToDownlink(base, transponder)) + offset)
        val calculated = calculatorTuning?.frequencies(transponder, position, offset)
        val tx = calculated?.txHz ?: position.getUplinkFreq(base)
        val model = settingsRepo.radioControlSettings.value.radioModel
        check(transponder.uplinkLow != null && controlUplinkMode(transponder) != null &&
            current.txMode != null && current.modeWarning == null && reachable(controller, model, tx, false)) {
            "TX mode or frequency not confirmed"
        }
        val rx = calculated?.rxHz ?: position.getDownlinkFreq(nominalRx)
        check(reachable(controller, model, rx, true)) { "RX outside radio range" }
        check(controller.updateTrackingBases(com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(
            calculated?.nominalRxHz ?: nominalRx,calculated?.nominalTxHz ?: base))) { "Radio base settings changed; retry after synchronization" }
        check(controller.setTrackingFrequencies(rx, tx) == FrequencyPairResult.APPLIED) {
            controller.remoteState?.value?.error ?: "RX/TX pair was not applied before TX"
        }
        _state.update { it.copy(targetTxFrequencyHz = trackingTarget(controller,tx,false), targetRxFrequencyHz = trackingTarget(controller,rx,true)) }
    }

    override fun setVoicePtt(enabled: Boolean) {
        if (!enabled) { cancelRemoteTransmit(); return }
        if (settingsRepo.radioControlSettings.value.pttMethod == RadioPttMethod.RECEIVE_ONLY) {
            failTrackingCommand("PTT is disabled"); return
        }
        if (hasTransmitClaim || _state.value.pttState != PttState.OFF) {
            failTrackingCommand("Another transmission is active"); return
        }
        val epoch = manualEpoch.incrementAndGet()
        manualJob = appScope.launch {
            try {
                val sample = sampleForTransmit(clock.nowMillis())
                transmitMutex.withLock {
                    check(manualEpoch.get() == epoch) { "PTT request cancelled" }
                    check(!hasTransmitClaim && _state.value.pttState == PttState.OFF) { "Another transmission is active" }
                    val controller = checkNotNull(txController) { "Radio is not connected" }
                    check(controller.remoteState?.value?.capabilities?.voicePtt == true) { "Radio has no remote voice PTT" }
                    check(_state.value.txMode.isFmMode()) { "Voice PTT requires FM; use CW text for linear satellites" }
                    val generation = controller.pttSafetyGeneration()
                    manualOwner = RadioTransmitOwner.VOICE
                    _state.update { it.copy(transmitOwner = manualOwner, pttState = PttState.ARMING, lastCommandError = null) }
                    prepareRemotePair(controller, sample)
                    check(manualEpoch.get() == epoch && controller.pttOnIfGeneration(generation)) {
                        controller.remoteState?.value?.error ?: "PTT ON was not confirmed"
                    }
                    _state.update { it.copy(pttState = PttState.ON) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                withContext(NonCancellable) {
                    transmitMutex.withLock {
                        if (manualOwner == RadioTransmitOwner.VOICE) forcePttOffLocked(error.message)
                        else _state.update { it.copy(lastCommandError = error.message, errorMessage = error.message) }
                    }
                }
            }
        }
    }

    override fun sendCw(text: String, wpm: Int) {
        if (settingsRepo.radioControlSettings.value.pttMethod == RadioPttMethod.RECEIVE_ONLY) {
            failTrackingCommand("PTT is disabled"); return
        }
        if (hasTransmitClaim || _state.value.pttState != PttState.OFF) {
            failTrackingCommand("Another transmission is active"); return
        }
        val epoch = manualEpoch.incrementAndGet()
        manualJob = appScope.launch {
            var claimed = false
            try {
                val normalized = CwTransmitText.normalize(text)
                val controller = checkNotNull(txController) { "Radio is not connected" }
                val caps = checkNotNull(controller.remoteState?.value?.capabilities)
                check(caps.cwText && wpm in caps.minimumWpm..caps.maximumWpm) { "CW speed outside firmware limits" }
                val sample = sampleForTransmit(clock.nowMillis())
                transmitMutex.withLock {
                    check(manualEpoch.get() == epoch && !hasTransmitClaim && _state.value.pttState == PttState.OFF) {
                        "Another transmission is active or request cancelled"
                    }
                    check(_state.value.txMode == "CW") { "Select a CW/linear transponder for CW transmission" }
                    manualOwner = RadioTransmitOwner.CW
                    claimed = true
                    _state.update { it.copy(transmitOwner = manualOwner, cwMessagePosition = 0,
                        cwMessageLength = normalized.length, lastCommandError = null) }
                    prepareRemotePair(controller, sample)
                }
                var sent = 0
                for (chunk in CwTransmitText.chunks(normalized, caps.maxCwText)) {
                    transmitMutex.withLock {
                        check(manualEpoch.get() == epoch && manualOwner == RadioTransmitOwner.CW)
                        check(controller.startCw(chunk, wpm)) {
                            controller.remoteState?.value?.error ?: "CW was not accepted"
                        }
                    }
                    val terminal = withTimeoutOrNull((chunk.length * 30L * 1200L / wpm) + 10_000L) {
                        controller.remoteState!!.first { !it.connected || it.cwState in
                            setOf(CwTransmitState.DONE, CwTransmitState.CANCELLED, CwTransmitState.FAILED) }
                    }
                    check(terminal?.connected == true && terminal.cwState == CwTransmitState.DONE) {
                        terminal?.error ?: "CW transmission cancelled or timed out"
                    }
                    sent += chunk.length
                    _state.update { it.copy(cwMessagePosition = sent) }
                }
                _state.update { it.copy(cwMessagePosition = normalized.length) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { _state.update { it.copy(lastCommandError = error.message, errorMessage = error.message) } }
            finally {
                withContext(NonCancellable) {
                    transmitMutex.withLock {
                        if (claimed && manualOwner == RadioTransmitOwner.CW) forcePttOffLocked(null)
                    }
                }
            }
        }
    }

    override fun setNativeCwOptions(options: com.rtbishop.look4sat.core.domain.repository.NativeCwOptions) = changeRadioSettings {
        if(txController?.setNativeCwOptions(options)!=true) failTrackingCommand("CW settings were not accepted")
        else { tuningRevision.incrementAndGet();tuningWake.trySend(Unit) }
    }

    override fun syncHandsetCwPresets() {
        if(macroSyncJob?.isActive==true || userFrequencyEditingBlocked()) {
            failTrackingCommand("Radio is busy");return
        }
        val radio=txController ?: return
        val presets=runCatching { HandsetMacroSync.normalize(settingsRepo.getRemoteCwPresets()) }
            .getOrElse {failTrackingCommand(it.message ?: "Invalid CW presets");return}
        macroSyncJob=appScope.launch {
            var staged=false
            try {
                check(radio.remoteState?.value?.capabilities?.handsetMacros==true) {"Upgrade the handset firmware to sync CW presets"}
                HandsetMacroSync.stage(presets,(java.security.SecureRandom().nextInt().toLong() and 0xffffffffL).coerceAtLeast(1),
                    radio.remoteState?.value?.capabilities?.handsetMacroSlots ?: 8) { data ->
                    transmitMutex.withLock {
                        check(txController===radio && radio.isConnected && !hasTransmitClaim && _state.value.pttState==PttState.OFF &&
                            radio.remoteState?.value?.let {it.transmitStateKnown && it.txSource==0}==true) {"Radio is busy or disconnected"}
                        if(data[0]==1.toByte())staged=true
                        radio.handsetMacroCommand(data)
                    }
                }
                val terminal=withTimeoutOrNull(300_000L) {
                    radio.remoteState!!.first { !it.connected || it.handsetMacroStatus?.busy==false }
                }
                check(terminal?.connected==true && terminal.handsetMacroStatus?.phase==8) {"CW preset synchronization cancelled or failed"}
                for(index in presets.indices) {
                    val saved=radio.handsetMacroCommand(byteArrayOf(0,index.toByte()))?.let(L4sProtocol::macroStatus)
                    check(saved?.text==presets[index]) {"CW preset readback failed for F${index+1}"}
                }
                staged=false
                diagnose("l4s/macros","Four handset CW presets saved and verified")
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(error:Exception) {failTrackingCommand(error.message ?: "CW preset synchronization failed")}
            finally {
                if(staged) withContext(NonCancellable) {
                    if(txController===radio && radio.isConnected && !HandsetMacroSync.cancel(radio::handsetMacroCommand))
                        diagnose("l4s/macros/cancel","Preset cleanup failed or timed out",ControlDiagnosticSeverity.WARNING)
                }
                tuningRevision.incrementAndGet();tuningWake.trySend(Unit)
            }
        }
    }

    override fun cancelHandsetCwSync() {
        macroSyncJob?.cancel()
        appScope.launch {txController?.let { radio ->
            if (!HandsetMacroSync.cancel(radio::handsetMacroCommand))
                failTrackingCommand("Could not cancel handset preset synchronization")
        }}
    }

    override fun cancelRemoteTransmit() {
        manualEpoch.incrementAndGet()
        txController?.invalidatePendingPttOn()
        manualJob?.cancel()
        appScope.launch { emergencyPttOff() }
    }

    private fun beginVoxTransmit(request: TxRequest): TxLease {
        val midpoint = request.waveformStartUtcMillis + request.waveformDurationMillis / 2L
        val lease = TxLease(
            id = nextLeaseId++,
            sessionGeneration = request.sessionGeneration,
            effectiveTxFrequencyHz = 0L,
            txDopplerCorrectionHz = 0L,
            waveformStartUtcMillis = request.waveformStartUtcMillis,
            waveformMidpointUtcMillis = midpoint,
            waveformDurationMillis = request.waveformDurationMillis,
            maximumPttMillis = request.maximumPttMillis.coerceAtMost(request.mode.maximumPttMillis),
            expectedSatelliteCatalogNumber = request.expectedSatelliteCatalogNumber,
            expectedTransponderUuid = request.expectedTransponderUuid,
            pttSafetyGeneration = 0L,
            automatic = request.automatic,
            usesVox = true
        )
        activeTxLease = lease
        _state.update {
            it.copy(
                pttState = PttState.OFF,
                txLeaseId = lease.id,
                txLeaseGeneration = lease.sessionGeneration,
                externalPtt = RadioPttMethod.VOX,
                lastCommandError = null
            )
        }
        return lease
    }

    override fun isTransmitLeaseValid(lease: TxLease): Boolean = activeTxLease==lease &&
        when {
            lease.usesVox -> lease.effectiveTxFrequencyHz == 0L || txController?.isConnected == true
            lease.usbPtt -> txController?.isConnected == true && usbPttTransport?.isConnected == true &&
                _state.value.pttState == PttState.ON
            else -> txController?.isConnected == true && _state.value.pttState == PttState.ON
        }

    override suspend fun confirmTransmitReady(lease: TxLease) {
        check(activeTxLease == lease) { "Transmit lease is stale" }
        val sample = if (lease.automatic && (!lease.usesVox || lease.effectiveTxFrequencyHz != 0L))
            runCatching { sampleForTransmit(maxOf(clock.nowMillis(), lease.waveformStartUtcMillis)) } else null
        transmitMutex.withLock { confirmTransmitLocked(lease, sample) }
    }

    private suspend fun confirmTransmitLocked(lease: TxLease, sample: Result<RadioSample>?) {
        if (lease.usesVox) {
            check(isTransmitLeaseValid(lease)) { "Transmit lease is stale" }
            if (lease.effectiveTxFrequencyHz != 0L) {
                check(pendingControls.get() == 0 && _state.value.isActive &&
                    _state.value.trackingPhase == TrackingPhase.READY &&
                    (!_state.value.dualRequired || rxController?.isConnected == true)) { "Radio tracking context changed" }
                if (lease.automatic) {
                    val orbit = checkNotNull(sample).getOrThrow()
                    validateAutomaticLease(lease, orbit)
                    check(orbit.current()) { "Radio tracking context changed" }
                }
            }
            return
        }
        val startedNanos = System.nanoTime()
        check(activeTxLease == lease) { "Transmit lease is stale" }
        updateCommandState(busy = true, pttState = PttState.ARMING)
        try {
            check(lease.usbPtt || radioProfile(settingsRepo.radioControlSettings.value.radioModel).capabilities.ptt) {
                "This radio does not support CAT PTT"
            }
            check(pendingControls.get() == 0 && (lease.diagnostic || _state.value.isActive &&
                _state.value.trackingPhase == TrackingPhase.READY)) { "Radio tracking context changed" }
            val orbit = sample?.getOrThrow()
            if (lease.automatic) validateAutomaticLease(lease, checkNotNull(orbit))
            val controller = checkNotNull(txController) { "TX radio is not connected" }
            val isOnTime = {
                activeTxLease == lease && orbit?.current?.invoke() != false &&
                    (lease.diagnostic || !_state.value.dualRequired || rxController?.isConnected == true) &&
                    (lease.keyingDeadlineNanos?.let { clock.snapshot().monotonicNanos < it } ?: true)
            }
            check(isOnTime()) { "FT4 keying deadline was missed" }
            val confirmed = withTimeoutOrNull(PTT_COMMAND_TIMEOUT_MILLIS) {
                if (lease.usbPtt) lineActor.executePttOn(lease.pttSafetyGeneration) {
                    activeTxLease == lease && controller.isConnected && isOnTime() && usbPttTransport?.setUsbPtt(true) == true
                } else controller.pttOnIfGeneration(lease.pttSafetyGeneration, isOnTime)
            } == true
            check(confirmed) { "PTT ON was not confirmed" }
            _state.update { it.copy(pttState = PttState.ON, lastCommandError = null) }
            diagnose("transmit/ptt", if (lease.usbPtt) "USB control line asserted lease=${lease.id}"
                else "PTT confirmed lease=${lease.id}")
            pttWatchdogJob?.cancel()
            pttWatchdogJob = appScope.launch {
                delay(lease.maximumPttMillis)
                if (activeTxLease == lease) emergencyPttOff()
            }
        } catch (error: Throwable) {
            forcePttOffLocked(error.message ?: "PTT ON failed")
            throw error
        } finally {
            commandLatencyEstimator.record((System.nanoTime() - startedNanos) / 1_000_000L)
            updateCommandState(busy = false)
        }
    }

    override fun recommendedPrepareLeadMillis(): Long {
        if (settingsRepo.radioControlSettings.value.catTransport == RadioControlSettings.TRANSPORT_VOX) {
            return 350L
        }
        // Include a tracking cycle already in flight and duplex mode/frequency readbacks,
        // including the first transmission before measured latency samples are available.
        val minimum = if (_state.value.splitMode) 2_000L else 1_500L
        return commandLatencyEstimator.p95WithMargin().coerceAtLeast(minimum)
    }

    override suspend fun endTransmit(lease: TxLease) {
        if (lease.usesVox) {
            transmitMutex.withLock {
                if (activeTxLease == lease) releaseVoxLeaseLocked()
            }
            return
        }
        txController?.invalidatePendingPttOn()
        val urgentOffConfirmed = activeTxLease == lease && sendUrgentPttOff()
        transmitMutex.withLock {
            if (activeTxLease != lease) return@withLock
            updateCommandState(busy = true)
            try {
                forcePttOffLocked(null, urgentOffConfirmed.takeIf { it })
            } finally {
                updateCommandState(busy = false)
            }
        }
    }

    private suspend fun cancelTrackingAndJoin() {
        txController?.invalidatePendingPttOn()
        val job = trackingJob
        trackingJob = null
        job?.cancelAndJoin()
        _state.update { it.copy(isActive = false, trackingPhase = TrackingPhase.IDLE) }
    }

    override suspend fun emergencyPttOff() {
        manualEpoch.incrementAndGet()
        manualJob?.cancel()
        if (activeTxLease?.usesVox == true ||
            settingsRepo.radioControlSettings.value.catTransport == RadioControlSettings.TRANSPORT_VOX
        ) {
            transmitMutex.withLock {
                if (activeTxLease?.usesVox == true) releaseVoxLeaseLocked()
            }
            return
        }
        // No app-owned CAT transmission can exist on this radio. Do not pretend
        // that an unsupported PTT OFF command confirmed an external PTT state.
        if (!connectedCatPttSupported && !hasTransmitClaim) return
        txController?.invalidatePendingPttOn()
        val urgentOffConfirmed = sendUrgentPttOff()
        transmitMutex.withLock {
            updateCommandState(busy = true)
            try {
                forcePttOffLocked(null, urgentOffConfirmed.takeIf { it })
            } finally {
                updateCommandState(busy = false)
            }
        }
    }

    private suspend fun releaseVoxLeaseLocked() {
        val lease = activeTxLease ?: return
        activeTxLease = null
        val released = withContext(NonCancellable) {
            if (lease.voxReleaseMillis > 0) delay(lease.voxReleaseMillis)
            val radioReady = lease.effectiveTxFrequencyHz == 0L || refreshCatTransmitState()
            restoreDataModeLocked() && radioReady
        }
        _state.update { it.copy(
            pttState = if (released) PttState.OFF else PttState.ERROR,
            txLeaseId = null,
            externalPtt = null,
            lastCommandError = if (released) null else "Radio release could not be confirmed"
        ) }
        tuningWake.trySend(Unit)
    }

    private suspend fun sendUrgentPttOff(): Boolean {
        // Reach the actor's urgent lane before waiting for a possibly suspended tracking cycle.
        val issued = System.nanoTime()
        val line = activeTxLease?.usbPtt == true
        diagnose("transmit/stop-request", "monotonicNs=$issued usbLine=$line")
        val accepted = withContext(NonCancellable) {
            if (activeTxLease?.usbPtt == true) {
                return@withContext withTimeoutOrNull(PTT_COMMAND_TIMEOUT_MILLIS) {
                    releaseUsbLine()
                } == true
            }
            val controller = txController
            if (controller?.isConnected == true) {
                withTimeoutOrNull(PTT_COMMAND_TIMEOUT_MILLIS) { controller.pttOff() } == true
            } else activeTxLease == null
        }
        val completed = System.nanoTime()
        diagnose("transmit/stop-result", "monotonicNs=$completed elapsedUs=${(completed-issued)/1000} " +
            "accepted=$accepted usbLine=$line rfStop=unmeasured")
        return accepted
    }

    private fun validateAutomaticWindow(request: TxRequest, pass: OrbitalPass) {
        val end = request.waveformStartUtcMillis + request.waveformDurationMillis
        check(end >= request.waveformStartUtcMillis) { "FT4 waveform window overflow" }
        check(request.waveformStartUtcMillis >= pass.aosTime && end <= pass.losTime) {
            "Automatic FT4 waveform is outside the selected pass"
        }
    }

    private fun validateAutomaticLease(lease: TxLease, sample: RadioSample) {
        val current = _state.value
        check(current.isActive && current.trackingPhase == TrackingPhase.READY) {
            "Satellite tracking is not ready"
        }
        val pass = checkNotNull(current.currentPass) { "No satellite pass is selected" }
        val transponder = checkNotNull(current.selectedTransponder) { "No transponder is selected" }
        check(pass.catNum == lease.expectedSatelliteCatalogNumber) { "Satellite context changed" }
        check(transponder.uuid == lease.expectedTransponderUuid) { "Transponder context changed" }
        validateAutomaticWindow(
            TxRequest(
                sessionGeneration = lease.sessionGeneration,
                waveformStartUtcMillis = lease.waveformStartUtcMillis,
                waveformDurationMillis = lease.waveformDurationMillis,
                expectedSatelliteCatalogNumber = lease.expectedSatelliteCatalogNumber,
                expectedTransponderUuid = lease.expectedTransponderUuid,
                automatic = true,
                maximumPttMillis = lease.maximumPttMillis
            ),
            pass
        )
        val now = clock.nowMillis()
        check(now <= lease.waveformStartUtcMillis + MAX_AUTOMATIC_START_LATENESS_MILLIS) {
            "Automatic FT4 transmit slot was missed"
        }
        check(sample.current()) { "Radio context changed during orbit calculation" }
        validateOrbitPosition(sample.position)
    }

    private fun validateOrbitPosition(position: com.rtbishop.look4sat.core.domain.predict.OrbitalPos) {
        check(
            position.aboveHorizon &&
                position.azimuth.isFinite() &&
                position.elevation.isFinite() &&
                position.distance.isFinite() &&
                position.distanceRate.isFinite()
        ) { "Satellite orbit position is not valid for automatic transmit" }
    }

    private suspend fun forcePttOffLocked(failure: String?, priorAcknowledged: Boolean? = null) {
        if (activeTxLease?.usesVox == true) {
            releaseVoxLeaseLocked()
            if (failure != null) failTrackingCommand(failure)
            return
        }
        pttWatchdogJob?.cancel()
        pttWatchdogJob = null
        val hadActiveLease = activeTxLease != null || manualOwner != RadioTransmitOwner.NONE
        manualJob?.cancel()
        manualJob = null
        manualOwner = RadioTransmitOwner.NONE
        val controller = txController
        val controllerWasConnected = controller?.isConnected == true
        val acknowledged = priorAcknowledged ?: withContext(NonCancellable) {
            if (activeTxLease?.usbPtt == true) {
                withTimeoutOrNull(PTT_COMMAND_TIMEOUT_MILLIS) {
                    releaseUsbLine()
                } == true
            } else if (controller?.isConnected == true) {
                withTimeoutOrNull(PTT_COMMAND_TIMEOUT_MILLIS) { controller.pttOff() } == true
            } else {
                !hadActiveLease
            }
        }
        val dataRestoreRequired = dataModeController != null
        val dataModeRestored = withContext(NonCancellable) { restoreDataModeLocked() }
        activeTxLease = null
        tuningRevision.incrementAndGet()
        val error = failure ?: when {
            !acknowledged -> "PTT OFF was not confirmed"
            !dataModeRestored -> "TX DATA mode could not be restored"
            else -> null
        }
        _state.update {
            it.copy(
                pttState = if (error == null) PttState.OFF else PttState.ERROR,
                txLeaseId = null,
                externalPtt = null,
                transmitOwner = RadioTransmitOwner.NONE,
                lastCommandError = error,
                errorMessage = error ?: it.errorMessage
            )
        }
        diagnose(
            "transmit/release",
            "pttOff=${if (!controllerWasConnected && !hadActiveLease) "not-required" else acknowledged.toString()} " +
                "dataRestored=${if (dataRestoreRequired) dataModeRestored.toString() else "not-required"}",
            if (error == null) ControlDiagnosticSeverity.INFO else ControlDiagnosticSeverity.ERROR
        )
        if (error == null && _state.value.isActive) tuningWake.trySend(Unit)
    }

    private suspend fun releaseUsbLine(): Boolean {
        val port = usbPttTransport ?: return false
        return lineActor.executePttOff { port.setUsbPtt(false) }
    }

    private suspend fun restoreDataModeLocked(): Boolean {
        val controller = dataModeController ?: return true
        savedAudioState?.let { snapshot ->
            savedAudioState=null;dataModeController=null;dataModeBaseMode=null;dataModeUsesSplit=false
            return controller.isConnected && controller.restoreAudioState(snapshot)
        }
        val baseMode = dataModeBaseMode ?: return true
        val split = dataModeUsesSplit
        dataModeController = null
        dataModeBaseMode = null
        dataModeUsesSplit = false
        if (!controller.isConnected) return false
        return if (split) {
            controller.setTxDataMode(enabled = false, baseMode = baseMode)
        } else {
            controller.setDataMode(enabled = false, baseMode = baseMode)
        }
    }

    private fun updateCommandState(busy: Boolean, pttState: PttState? = null) {
        _state.update { current ->
            current.copy(
                commandBusy = busy,
                pttState = pttState ?: current.pttState
            )
        }
    }

    private fun updateCommandFailure(error: Throwable) {
        val message = error.message ?: error.javaClass.simpleName
        diagnose("command/failure", message, ControlDiagnosticSeverity.ERROR)
        _state.update { it.copy(trackingPhase = TrackingPhase.ERROR, lastCommandError = message, errorMessage = message) }
    }

    // ── Tracking ────────────────────────────────────────────────────────────

    override fun startTracking(pass: OrbitalPass, transponder: SatRadio, txBaseFreqHz: Long?) {
        if(userFrequencyEditingBlocked()){failTrackingCommand(frequencyEditingBlockMessage());return}
        if(radioProfile(settingsRepo.radioControlSettings.value.radioModel).isL4s ||
            txController?.supportsPttReadback==true || rxController?.supportsPttReadback==true) {
            val editEpoch=manualEpoch.get()
            appScope.launch {transmitMutex.withLock {
                if(!userFrequencyEditingBlocked() && editEpoch==manualEpoch.get() && authorizeFrequencyEdit())
                    startTrackingAccepted(pass,transponder,txBaseFreqHz)
            }}
        } else startTrackingAccepted(pass,transponder,txBaseFreqHz)
    }
    private fun startTrackingAccepted(pass:OrbitalPass,transponder:SatRadio,txBaseFreqHz:Long?) {
        if (_state.value.selectedTransponder?.uuid != transponder.uuid || _state.value.currentPass?.catNum != pass.catNum) {
            calculatorTuning=null
            nativeBaseOverride=savedBaseFrequencies(transponder)
        }
        if(nativeBaseOverride==null && calculatorTuning==null) nativeBaseOverride=savedBaseFrequencies(transponder)
        val initialTx = if (transponder.uplinkLow != null) {
            nativeBaseOverride?.txHz ?: txBaseFreqHz ?: transponder.uplinkCenterFrequency()
        } else null
        applyDataToneDefault(transponder)
        diagnose("tracking/start", "satellite=${pass.catNum} transponderSelected=true")
        txController?.invalidatePendingPttOn()
        val previousJob = trackingJob
        previousJob?.cancel()
        _state.update {
            it.copy(
                isActive = false,
                trackingPhase = TrackingPhase.INITIALIZING,
                modeWarning = null, rangeWarning = null, lastTuneMillis = null, catModes = modes(transponder),
                waitingForCatWindow = ft4Coordination.active,
                currentPass = pass,
                selectedTransponder = transponder,
                txBaseFrequencyHz = initialTx,
                txFrequencyHz = null,
                rxFrequencyHz = null,
                nominalRxFrequencyHz=nativeBaseOverride?.rxHz,nominalTxFrequencyHz=initialTx,referenceDirty=false,
                txTuning = null, rxTuning = null,
                calculatorLinked=calculatorTuning!=null,
                lastCommandError = null
            )
        }
        trackingJob = appScope.launch {
            try {
                withContext(NonCancellable) { previousJob?.join() }
                currentCoroutineContext().ensureActive()
                if (hasTransmitClaim) emergencyPttOff()
                val isSplit = _state.value.splitMode
                val setupBudget = awaitFt4ControlWindow()
                _state.update { it.copy(waitingForCatWindow = false) }
                withContext(setupBudget ?: kotlin.coroutines.EmptyCoroutineContext) {
                    if (isSplit) runSplitTracking(transponder, initialTx)
                    else runDualRadioTracking(transponder, initialTx)
                }
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                failTrackingInitialization("Radio setup was interrupted")
            } catch (error: Throwable) {
                failTrackingInitialization(error.message ?: error.javaClass.simpleName)
            }
        }
    }

    // ── Dual-radio tracking (Yaesu or two IC-705s) ──────────────────────────

    private suspend fun runDualRadioTracking(transponder: SatRadio, initialTxBaseFreqHz: Long?) {
        val tx = txController
        val rx = rxController
        if(tx?.isConnected!=true && rx?.isConnected!=true &&
            settingsRepo.radioControlSettings.value.catTransport!=RadioControlSettings.TRANSPORT_VOX) {
            return failTrackingInitialization("No CAT radio is connected")
        }

        transmitMutex.withLock {
            // Initial setup: set band/mode/CTCSS on both radios
            val txMode = controlUplinkMode(transponder)
            val rxMode = controlDownlinkMode(transponder, txMode)

            Log.i(tag, "DualRadio start: txMode=$txMode rxMode=$rxMode")

            if (settingsRepo.radioControlSettings.value.radioModel == RadioControlSettings.MODEL_ICOM_IC820) {
                val txNominal = initialTxBaseFreqHz ?: transponder.uplinkCenterFrequency()
                val rxNominal = transponder.downlinkLow
                if (tx?.isConnected == true && txNominal != null && !tx.setBand(txNominal)) {
                    return failTrackingInitialization("IC-820 TX band access was not acknowledged")
                }
                if (rx?.isConnected == true && rxNominal != null && !rx.setBand(rxNominal)) {
                    return failTrackingInitialization("IC-820 RX band access was not acknowledged")
                }
            }

            if (tx != null && tx.isConnected && txMode != null && transponder.uplinkLow != null) {
                if (settingsRepo.radioControlSettings.value.radioModel == RadioControlSettings.MODEL_YAESU_FT991 &&
                    !tx.setSplitMode(false)) return failTrackingInitialization("FT-991 TX VFO A was not confirmed")
                Log.d(tag, "Setting TX mode: $txMode")
                if (!catAttempt { tx.setMode(txMode) }) warnMode("TX mode not confirmed · PTT blocked")
            }
            if (rx != null && rx.isConnected && rxMode != null && rx.supportsFrequencyControl) {
                Log.d(tag, "Setting RX mode: $rxMode")
                if (!catAttempt { rx.setMode(rxMode) }) warnMode("RX mode not confirmed · frequency only")
            }
            if (tx != null && tx.isConnected && transponder.uplinkLow != null && txMode != null) {
                val tone = _state.value.ctcssTone.takeIf { txMode.isFmMode() }
                val ctcssOk = if (tone != null) {
                    Log.d(tag, "Setting CTCSS: ${tone}Hz")
                    tx.setCtcssTone(tone) && tx.setCtcssMode(true)
                } else {
                    tx.setCtcssMode(false)
                }
                if (!ctcssOk) warnMode("TX CTCSS not confirmed · PTT blocked")
            }
            if(nativeBaseOverride==null) {
                val txBase=if(transponder.uplinkLow==null)null else initialTxBaseFreqHz ?: transponder.uplinkCenterFrequency()
                val rxBase=txBase?.let { TransponderMapper.mapUplinkToDownlink(it,transponder) } ?: transponder.downlinkLow
                val offset=if(DopplerFrequencyCalculator.isLinearTransponder(transponder))
                    DopplerFrequencyCalculator.parseOffsetHz(settingsRepo.getSatelliteOffset(_state.value.currentPass?.catNum ?: transponder.catnum ?: 0)) else 0L
                if(rxBase!=null)nativeBaseOverride=com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(rxBase+offset,txBase)
            }
            _state.update {
                it.copy(
                    isActive = true,
                    trackingPhase = TrackingPhase.READY,
                    txMode = txMode,
                    rxMode = rxMode,
                    txBaseFrequencyHz = if (transponder.uplinkLow==null) null else
                        if(nativeBaseOverride!=null) nativeBaseOverride?.txHz else initialTxBaseFreqHz ?: transponder.uplinkCenterFrequency()
                )
            }
            diagnose("tracking/ready", "mode=dual-radio")
        }

        runTrackingLoop(split = false)
    }

    // ── Icom single-radio duplex tracking ───────────────────────────────────

    private suspend fun runSplitTracking(transponder: SatRadio, initialTxBaseFreqHz: Long?) {
        val radio = txController
            ?: return failTrackingInitialization("TX radio is not connected")
        if (!radio.isConnected) return failTrackingInitialization("TX radio is not connected")
        val connection = settingsRepo.radioControlSettings.value
        val nativeFt817 = connection.radioModel == RadioControlSettings.MODEL_YAESU_FT817 &&
            !(connection.catTransport == RadioControlSettings.TRANSPORT_TCP && connection.tcpProtocol == RadioControlSettings.TCP_PROTOCOL_HAMLIB)
        if (nativeFt817 || !radioProfile(connection.radioModel).capabilities.singleRadioSplit) {
            runPresetSingleTracking(transponder, initialTxBaseFreqHz)
            return
        }
        if (radioProfile(settingsRepo.radioControlSettings.value.radioModel).isN76) {
            runN76Tracking(radio, transponder, initialTxBaseFreqHz)
            return
        }

        val isSatelliteMode = _state.value.satelliteMode
        val addressedVfos = settingsRepo.radioControlSettings.value.let {
            it.radioModel == RadioControlSettings.MODEL_ICOM_IC705 &&
                !(it.catTransport == RadioControlSettings.TRANSPORT_TCP && it.tcpProtocol == RadioControlSettings.TCP_PROTOCOL_HAMLIB)
        }

        transmitMutex.withLock {
            if(!selectProfileContext(radio,transponder)) return failTrackingInitialization("Radio context was not acknowledged")
            val txMode = controlUplinkMode(transponder)
            val rxMode = controlDownlinkMode(transponder, txMode)
            // Compute nominal base frequencies
            val txCenter = transponder.uplinkCenterFrequency()
            val rxNominal = nativeBaseOverride?.rxHz ?: if (txCenter != null) {
                TransponderMapper.mapUplinkToDownlink(initialTxBaseFreqHz ?: txCenter, transponder)
            } else transponder.downlinkLow

            val reference=nativeBaseOverride
            val txBase = if (transponder.uplinkLow==null) null else if(reference!=null)reference.txHz else initialTxBaseFreqHz ?: txCenter
            if(radioProfile(settingsRepo.radioControlSettings.value.radioModel).isL4s && nativeBaseOverride==null && rxNominal!=null)
                nativeBaseOverride=com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(rxNominal,txBase)
            else if(nativeBaseOverride==null && rxNominal!=null) {
                val offset=if(DopplerFrequencyCalculator.isLinearTransponder(transponder))
                    DopplerFrequencyCalculator.parseOffsetHz(settingsRepo.getSatelliteOffset(_state.value.currentPass?.catNum ?: transponder.catnum ?: 0)) else 0L
                nativeBaseOverride=com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(rxNominal+offset,txBase)
            }
            Log.i(tag, "Icom duplex setup: txBase=${txBase}Hz rxNominal=${rxNominal}Hz txMode=$txMode rxMode=$rxMode")

            // ── Initial setup sequence ──────────────────────────────────────────
            // Explicitly select each VFO/band, then configure frequency and mode.
            // ACK from each command gates the next — no fixed delays needed.

            // Satellite-capable Icoms expose MAIN/SUB only after their dedicated mode is enabled.
            if (isSatelliteMode && !radio.setSplitMode(enabled = true)) {
                return failTrackingInitialization("Satellite mode was not acknowledged")
            }
            if (!isSatelliteMode && !radio.setSplitMode(enabled = false)) {
                return failTrackingInitialization("Split mode could not be reset before setup")
            }

            // VFO-A or MAIN = RX (downlink)
            Log.d(tag, "Duplex init: selecting RX target (VFO-A/MAIN)")
            if (!radio.setVfo(vfoA = true)) return failTrackingInitialization("RX target selection was not acknowledged")
            if (rxNominal != null && reachable(radio, settingsRepo.radioControlSettings.value.radioModel, rxNominal, true)) {
                Log.d(tag, "Duplex init: RX band for ${rxNominal}Hz")
                if (!radio.setBand(rxNominal)) return failTrackingInitialization("RX band was not acknowledged")
                Log.d(tag, "Duplex init: RX freq=${rxNominal}Hz")
                val applied = catAttempt { if (addressedVfos) radio.setWorkingFrequency(rxNominal) else radio.setFrequency(rxNominal) }
                if (!applied) failTrackingCommand("RX frequency was not acknowledged")
            }

            // VFO-B or SUB = TX (uplink)
            Log.d(tag, "Duplex init: selecting TX target (VFO-B/SUB)")
            if (txBase != null && !addressedVfos && !radio.setVfo(vfoA = false)) return failTrackingInitialization("TX target selection was not acknowledged")
            if (txBase != null && reachable(radio, settingsRepo.radioControlSettings.value.radioModel, txBase, false)) {
                Log.d(tag, "Duplex init: TX band for ${txBase}Hz")
                if (!radio.setBand(txBase)) return failTrackingInitialization("TX band was not acknowledged")
                Log.d(tag, "Duplex init: TX freq=${txBase}Hz")
                val applied = catAttempt { if (addressedVfos) radio.setTxVfoFrequency(txBase) else radio.setFrequency(txBase) }
                if (!applied) failTrackingCommand("TX frequency was not acknowledged")
            }
            if ((rxMode != null || txMode != null) && !catAttempt { radio.setSplitModes(rxMode, txMode) }) {
                warnMode("Split modes not confirmed · PTT blocked")
            }
            val splitTone = _state.value.ctcssTone.takeIf { txMode.isFmMode() }
            Log.d(tag, "Split init: TX CTCSS=${splitTone ?: "OFF"}")
            if (txBase != null && txMode != null && !configureSplitTone(radio,splitTone,txMode,transponder)) {
                return failTrackingInitialization("CTCSS command was not acknowledged")
            }

            // Enable ordinary split when dedicated satellite mode is not selected.
            Log.d(tag, "Split init: returning to VFO-A, then enabling SPLIT mode")
            if (!radio.setVfo(vfoA = true) || (!isSatelliteMode && !radio.setSplitMode(enabled = txBase != null))) {
                return failTrackingInitialization("Split mode was not acknowledged")
            }

            _state.update {
                it.copy(
                    isActive = true,
                    trackingPhase = TrackingPhase.READY,
                    txMode = txMode,
                    rxMode = rxMode,
                    txBaseFrequencyHz = txBase
                )
            }
            diagnose("tracking/ready", "mode=single-radio split=true satellite=$isSatelliteMode")
            Log.i(tag, "Icom duplex init done — entering tracking loop")

        }
        runTrackingLoop(split = true)
    }

    private suspend fun runN76Tracking(radio: IRadioController, transponder: SatRadio, initialTxBaseFreqHz: Long?) {
        val pass = _state.value.currentPass ?: return failTrackingInitialization("No satellite selected")
        val now = clock.nowMillis()
        val sample = sampleForTransmit(now)
        val position = sample.position
        try {
            transmitMutex.withLock {
                if (!sample.current()) return failTrackingInitialization("N76 tracking context changed")
                if (!selectProfileContext(radio, transponder)) return failTrackingInitialization("N76 context was not acknowledged")
                val txMode = controlUplinkMode(transponder)
                val rxMode = controlDownlinkMode(transponder, txMode)
                if (!catAttempt { radio.setSplitModes(rxMode, txMode) }) warnMode("N76 FM mode not confirmed · PTT blocked")
                val txBase = if (transponder.uplinkLow == null) null else
                    if(nativeBaseOverride!=null) nativeBaseOverride?.txHz else initialTxBaseFreqHz ?: transponder.uplinkCenterFrequency()
                val rxBase = nativeBaseOverride?.rxHz ?: txBase?.let { TransponderMapper.mapUplinkToDownlink(it, transponder) }
                    ?: transponder.downlinkLow ?: return failTrackingInitialization("No downlink frequency")
                if (nativeBaseOverride == null) nativeBaseOverride =
                    com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(rxBase, txBase)
                if (!radio.configureTxCtcss(_state.value.ctcssTone.takeIf { txBase != null }))
                    return failTrackingInitialization("N76 CTCSS was not accepted")
                if (!sample.current()) return failTrackingInitialization("N76 tracking context changed")
                val displayOk = radio.updateTrackingDisplay(com.rtbishop.look4sat.core.domain.repository.RadioTrackingDisplay(
                        pass.name, Math.toDegrees(position.azimuth), Math.toDegrees(position.elevation),
                        distanceKm = position.distance, altitudeKm = position.altitude,
                        secondsUntilAos = ((pass.aosTime - now) / 1000).coerceAtLeast(0)))
                val rxTarget = position.getDownlinkFreq(rxBase)
                val txTarget = txBase?.let(position::getUplinkFreq)?.takeIf {
                    reachable(radio, RadioControlSettings.MODEL_VERO_N76, it, false)
                }
                if (!displayOk || reachable(radio, RadioControlSettings.MODEL_VERO_N76, rxTarget, true) &&
                    radio.setTrackingFrequencies(rxTarget, txTarget) != FrequencyPairResult.APPLIED)
                    failTrackingCommand("N76 satellite frequency pair was not acknowledged")
                _state.update { it.copy(isActive = true, trackingPhase = TrackingPhase.READY,
                    txMode = txMode, rxMode = rxMode, txBaseFrequencyHz = txBase,
                    ctcssTone = if (radio.remoteState?.value != null) radio.remoteState?.value?.txCtcssHz
                        else _state.value.ctcssTone.takeUnless { txBase == null }) }
                diagnose("tracking/ready", "mode=N76 native-satellite")
            }
            runTrackingLoop(split = true)
        } finally {
            withContext(NonCancellable + Ft4CatBudget.cleanup) {
                if (radio.isConnected) radio.setSplitMode(false)
            }
        }
    }

    // A cycle and a settings change own the same lock as transmit preparation.
    // During PTT, hold both CAT legs and suppress dial-change detection.
    private suspend fun runPresetSingleTracking(transponder: SatRadio, initialTxBaseFreqHz: Long?) {
        val radio = txController?.takeIf { it.isConnected }
            ?: return failTrackingInitialization("No CAT radio is connected")
        transmitMutex.withLock {
            val txBase = if (transponder.uplinkLow == null) null else initialTxBaseFreqHz ?: transponder.uplinkCenterFrequency()
            val rxBase = transponder.downlinkLow
            val model = settingsRepo.radioControlSettings.value.radioModel
            val ic820 = model == RadioControlSettings.MODEL_ICOM_IC820
            val nativeYaesu = model == RadioControlSettings.MODEL_YAESU_FT817 && radio.supportsAtomicPair
            if (nativeYaesu && !radio.prepareTrackingContext(radioContextKey(transponder.uuid))) {
                return failTrackingInitialization("Yaesu receive VFO could not be read; see yaesu diagnostics")
            }
            val txMode = controlUplinkMode(transponder)
            val rxMode = controlDownlinkMode(transponder, txMode)
            val rxAllowed = rxBase != null && reachable(radio, model, rxBase, true)
            val txAllowed = txBase == null || reachable(radio, model, txBase, false)
            if (nativeYaesu) {
                if (!radio.setSplitMode(txBase != null)) return failTrackingInitialization("Yaesu SPLIT was not confirmed")
                if ((rxMode != null || txMode != null) && !catAttempt { radio.setSplitModes(rxMode, txMode) })
                    warnMode("Yaesu modes not confirmed · PTT blocked")
                if (txBase != null && !radio.configureTxCtcss(_state.value.ctcssTone.takeIf { txMode.isFmMode() })) {
                    return failTrackingInitialization("Yaesu TX tone setup was not acknowledged")
                }
                if (rxAllowed && txAllowed && rxBase != null &&
                    radio.setTrackingFrequencies(rxBase, txBase) != FrequencyPairResult.APPLIED) {
                    failTrackingCommand("Yaesu initial frequency pair was not confirmed")
                }
            }
            // IC-820 MAIN can initially be VHF or UHF. Align physical roles
            // before assigning modes: SATL MAIN transmits, SUB receives.
            // Leave SATL-N/REV choice under the operator's control.
            if (ic820 && rxBase != null && txBase != null &&
                !radio.prepareSatelliteBands(rxBase, txBase)) {
                return failTrackingInitialization("IC-820 MAIN/SUB band alignment failed; see civ/band-align diagnostics")
            }
            if (ic820 && (rxMode != null || txMode != null) && !catAttempt { radio.setSplitModes(rxMode, txMode) }) {
                warnMode("IC-820 MAIN/SUB modes not confirmed · PTT blocked")
            }
            if (ic820 && rxAllowed && txAllowed && radio.supportsAtomicPair && rxBase != null &&
                radio.setTrackingFrequencies(rxBase, txBase) != FrequencyPairResult.APPLIED) {
                return failTrackingInitialization("IC-820 initial frequency pair was not confirmed")
            }
            if (nativeBaseOverride == null && rxBase != null) {
                val offset = if (DopplerFrequencyCalculator.isLinearTransponder(transponder))
                    DopplerFrequencyCalculator.parseOffsetHz(settingsRepo.getSatelliteOffset(transponder.catnum ?: 0)) else 0L
                nativeBaseOverride = com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(rxBase + offset, txBase)
            }
            _state.update { it.copy(isActive = true, trackingPhase = TrackingPhase.READY,
                txMode = txMode, rxMode = rxMode,
                txBaseFrequencyHz = if (transponder.uplinkLow != null) nativeBaseOverride?.txHz ?: txBase else null) }
            diagnose("tracking/ready", if (ic820)
                "mode=ic820-main-tx-sub-rx; independent CI-V band access"
                else if (nativeYaesu) "mode=yaesu-native-split; preserve operator RX VFO"
                else "mode=single-radio-preset; radio owns TX/RX mode and VFO selection")
        }
        runTrackingLoop(split = true, presetSingle = true)
    }

    // The setup window applies only to initialization. Each cycle installs its own deadline.
    private suspend fun runTrackingLoop(split: Boolean, presetSingle: Boolean = false) =
        withContext(Ft4CatBudget.cleanup) { trackCycles(split, presetSingle) }

    private suspend fun trackCycles(split: Boolean, presetSingle: Boolean) {
        var lastSetTx: Long? = null
        var lastSetRx: Long? = null
        var txDialReference: DialFrequencyReference? = null
        var rxDialReference: DialFrequencyReference? = null
        fun anchor(previous: DialFrequencyReference?, nominal: Long, actual: Long): DialFrequencyReference {
            if (previous?.nominalHz == nominal && previous.commandedHz == actual) return previous
            return DialFrequencyReference(nominal, actual, previous?.commandedHz, clock.snapshot().monotonicNanos)
        }
        var dialFollowState = DialFollowState()
        var revision = -1L
        var previousOffset: Long? = null
        var frozenLastCycle = false
        var lastFt4Slot: Long? = null
        var lastIc820DialRead = 0L
        // An endpoint absent at start is left for the explicit retry action.
        val recoverablePair = txController?.isConnected == true && rxController?.isConnected == true
        var reconnectAttempts = 0
        var nextReconnect = 0L
        var consecutiveFailures = 0
        while (currentCoroutineContext().isActive && _state.value.isActive) {
            val window = Ft4CatWindow.following(clock.nowMillis()).takeIf { ft4Coordination.active }
            val budget = window?.let { Ft4CatBudget(it, clock) }
            try {
                val cycleRevision = tuningRevision.get()
                val epoch = connectionEpoch.get()
                val sampled = _state.value
                // Reopen only the missing endpoint. Never replay an old command or
                // reconnect after an explicit stop, settings change, or PTT claim.
                if (recoverablePair && !split && sampled.missingRadio != null && reconnectAttempts < 3 &&
                    clock.nowMillis() >= nextReconnect && !sampled.frequencyEditingLocked &&
                    !ft4Coordination.active && sampled.selectedTransponder?.uplinkLow != null) {
                    nextReconnect = clock.nowMillis() + (2_000L shl reconnectAttempts++)
                    val session = trackingJob
                    appScope.launch {
                        connectionLifecycle.connect(onDuplicate = {}) {
                            transmitMutex.withLock {
                                val live = _state.value
                                if (trackingJob !== session || session?.isActive != true || !live.isActive ||
                                    live.selectedTransponder != sampled.selectedTransponder || live.frequencyEditingLocked ||
                                    hasTransmitClaim || pendingControls.get() != 0 || live.missingRadio == null) return@withLock
                                retryPartialConnection(whileTracking = true)
                                val ready = _state.value
                                if (trackingJob === session && session.isActive && ready.missingRadio == null &&
                                    ready.isActive && !ready.frequencyEditingLocked && !hasTransmitClaim &&
                                    ready.currentPass != null && ready.selectedTransponder == sampled.selectedTransponder) {
                                    startTrackingAccepted(checkNotNull(ready.currentPass), checkNotNull(ready.selectedTransponder),
                                        ready.txBaseFrequencyHz)
                                }
                            }
                        }
                    }
                }
                val pass = sampled.currentPass ?: break
                val transponder = sampled.selectedTransponder ?: break
                val station = settingsRepo.stationPosition.value
                val sample = clock.snapshot()
                val midpointTime = if (window != null && budget != null &&
                    budget.remainingMillis() >= 450L && lastFt4Slot != window.nextSlotUtcMillis &&
                    window != ft4Coordination.reservedWindow) window.midpointUtcMillis else null
                val samples = if (sample.utcMillis < pass.losTime)
                    satelliteRepo.radioPositions(pass.orbitalObject, station, sample.utcMillis, midpointTime) else null
                val position = samples?.first
                val midpointPosition = samples?.second
                val guard = RadioTargetGuard {
                    val time = clock.snapshot()
                    val elapsed = (time.monotonicNanos - sample.monotonicNanos) / 1_000_000L
                    cycleRevision == tuningRevision.get() && epoch == connectionEpoch.get() &&
                        _state.value.isActive && _state.value.currentPass == pass &&
                        _state.value.selectedTransponder == transponder && station == settingsRepo.stationPosition.value &&
                        time.utcMillis < pass.losTime && elapsed >= 0L &&
                        kotlin.math.abs(time.utcMillis - sample.utcMillis - elapsed) <= 250L &&
                        (window != null || !ft4Coordination.active)
                }
                withContext(guard + (budget ?: kotlin.coroutines.EmptyCoroutineContext)) {
                transmitMutex.withLock {
                    val mayTune = pendingControls.get()==0 && (budget == null || (midpointPosition != null && budget.remainingMillis() >= 450L &&
                        lastFt4Slot != window.nextSlotUtcMillis && window != ft4Coordination.reservedWindow))
                    if (!_state.value.isActive || _state.value.currentPass != pass || cycleRevision != tuningRevision.get()) return@withLock
                    val now = clock.nowMillis()
                    if (now >= pass.losTime) {
                        val current = _state.value
                        if (hasTransmitClaim || (connectedCatPttSupported &&
                            (current.pttState!=PttState.OFF || txController?.remoteState?.value?.txSource?.let {it!=0}==true)))
                            forcePttOffLocked(null)
                        _state.update { it.copy(isActive = false, trackingPhase = TrackingPhase.IDLE,
                            lastCommandError = "Satellite pass reached LOS") }
                        return@withLock
                    }
                    if (position == null) return@withLock
                    guard.checkCurrent()
                    if (!hasTransmitClaim && mayTune) refreshCatTransmitState()
                    val current = _state.value
                    val isLinear = DopplerFrequencyCalculator.isLinearTransponder(transponder)
                    val controlSettings = settingsRepo.radioControlSettings.value
                    val dialDeadband = if (isLinear) {
                        controlSettings.linearDialDeadbandHz
                    } else {
                        controlSettings.fmDialDeadbandHz
                    }
                    val offset = if (isLinear) {
                        DopplerFrequencyCalculator.parseOffsetHz(settingsRepo.getSatelliteOffset(pass.catNum))
                    } else 0L
                    if (previousOffset!=null && previousOffset!=offset && calculatorTuning==null &&
                        !radioProfile(controlSettings.radioModel).isL4s) {
                        nativeBaseOverride=nativeBaseOverride?.let { it.copy(rxHz=Math.addExact(it.rxHz,offset-previousOffset!!)) }
                    }
                    if (revision != cycleRevision || previousOffset != offset) {
                        dialFollowState = DialFollowState()
                        lastSetTx = null
                        lastSetRx = null
                        txDialReference = null
                        rxDialReference = null
                        revision = cycleRevision
                        previousOffset = offset
                    }
                    val tx = txController
                    val rx = if (split) tx else rxController
                    if (budget == null && tx?.remoteState?.value?.capabilities?.trackingDisplay==true) {
                        tx.updateTrackingDisplay(com.rtbishop.look4sat.core.domain.repository.RadioTrackingDisplay(
                            pass.name,Math.toDegrees(position.azimuth),Math.toDegrees(position.elevation),
                            tx.remoteState?.value?.let { profileKey(it,transponder) } ?: radioContextKey(transponder.uuid),
                            distanceKm = position.distance, altitudeKm = position.altitude,
                            secondsUntilAos = ((pass.aosTime - now) / 1000).coerceAtLeast(0),
                            secondsUntilLos = ((pass.losTime - now) / 1000).coerceAtLeast(0),
                            passPhase = when {now < pass.aosTime -> 1;now < pass.losTime -> 2;else -> 3} ))
                    }
                    // Keep BOTH RX and TX fixed during all transmission, including CW gaps.
                    val frozen = hasTransmitClaim || !current.catTransmitStateKnown || current.catTransmitting ||
                        current.pttState != PttState.OFF || tx?.remoteState?.value?.txSource?.let { it!=0 }==true ||
                        tx?.remoteState?.value?.nativeMenuOpen==true || tx?.remoteState?.value?.transmitStateKnown==false ||
                        tx?.remoteState?.value?.profileStore?.busy==true || tx?.remoteState?.value?.handsetMacroStatus?.busy==true
                    if (frozen != frozenLastCycle) {
                        diagnose(if (frozen) "tracking/frequency-held" else "tracking/frequency-resumed",
                            "txLease=$hasTransmitClaim catKnown=${current.catTransmitStateKnown} " +
                                "catTx=${current.catTransmitting} ptt=${current.pttState}")
                    }
                    if (frozenLastCycle && !frozen) {
                        lastSetTx = null
                        lastSetRx = null
                    }
                    frozenLastCycle = frozen
                    var base = current.txBaseFrequencyHz
                    val calculated = calculatorTuning?.frequencies(transponder, position, offset)
                    if (calculated != null) base = calculated.nominalTxHz
                    var observedTx = current.txFrequencyHz
                    var observedRx = current.rxFrequencyHz
                    var txEvidence = current.txTuning
                    var rxEvidence = current.rxTuning
                    var confirmedNow = false
                    if (tx?.isConnected != true) { lastSetTx = null; txEvidence = null }
                    if (rx?.isConnected != true) { lastSetRx = null; rxEvidence = null }
                    val rxModel = if (split) controlSettings.radioModel else controlSettings.forRxEndpoint().radioModel
                    suspend fun readTx() = if (split) tx?.readTxVfoFrequency() else tx?.readFrequencyAndMode()?.first
                    suspend fun readRx() = if (split) rx?.readWorkingFrequency() else rx?.readFrequencyAndMode()?.first
                    // Do not change the nominal pair under a waveform, even from the RX dial.
                    val ic820ManualDial = presetSingle && tx?.supportsAtomicPair == true &&
                        controlSettings.radioModel == RadioControlSettings.MODEL_ICOM_IC820
                    val pollIc820Dial = !frozen && ic820ManualDial && calculated == null &&
                        lastSetRx != null &&
                        (dialFollowState.activeLeg != null || now - lastIc820DialRead >= 2_000L) &&
                        (budget == null || mayTune && budget.remainingMillis() >= 1_000L)
                    val dialPair = if (pollIc820Dial) {
                        lastIc820DialRead = now
                        tx.readTrackingFrequencies(allowBandExchange = !ft4Coordination.active)
                    } else null
                    if (!frozen && (budget == null && !presetSingle || dialPair != null) &&
                        calculated == null && tx?.remoteState==null) {
                        suspend fun sampleDial(leg: DialLeg): Boolean {
                            val controller = if (leg == DialLeg.TX) tx else rx
                            val commanded = if (leg == DialLeg.TX) lastSetTx else lastSetRx
                            if (controller?.isConnected != true || commanded == null ||
                                base == null && (leg == DialLeg.TX || !ic820ManualDial)) return false
                            val frequency = (if (dialPair != null) {
                                if (leg == DialLeg.TX) dialPair.txHz else dialPair.rxHz
                            } else if (leg == DialLeg.TX) readTx() else readRx())
                                ?: return dialFollowState.activeLeg != null
                            val reference = if (leg == DialLeg.TX) txDialReference else rxDialReference
                            if (reference?.possibleLateReply(frequency, clock.snapshot().monotonicNanos) == true) {
                                dialFollowState = DialFollowState(leg)
                                return true
                            }
                            if (leg == DialLeg.TX) observedTx = frequency else observedRx = frequency
                            val result = DialFollowPolicy.update(
                                state = dialFollowState,
                                leg = leg,
                                observedFrequencyHz = frequency,
                                commandedFrequencyHz = commanded,
                                nowMillis = clock.nowMillis(),
                                deadbandHz = dialDeadband,
                                settleMillis = controlSettings.dialSettleMillis
                            )
                            dialFollowState = result.state
                            result.acceptedFrequencyHz?.let { acceptedFrequency ->
                                val candidate = reference?.nominalFor(acceptedFrequency)
                                val nominalLeg = if(leg==DialLeg.TX) current.nominalTxFrequencyHz else current.nominalRxFrequencyHz
                                if (candidate != null && candidate > 0L && nominalLeg!=null && kotlin.math.abs(candidate-nominalLeg)<=1_000_000L) {
                                    val rxReference=nativeBaseOverride?.rxHz ?: current.nominalRxFrequencyHz
                                    if ((dialPair != null || split && current.satelliteMode) && isLinear) {
                                        val pairedRx = if (leg == DialLeg.RX) candidate
                                            else TransponderMapper.mapUplinkToDownlink(candidate, transponder)?.plus(offset)
                                        val pairedTx = if (leg == DialLeg.TX) candidate
                                            else TransponderMapper.mapDownlinkToUplink(candidate - offset, transponder)
                                        if (pairedRx != null && pairedTx != null) {
                                            nativeBaseOverride = com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(pairedRx, pairedTx)
                                            base = pairedTx
                                        }
                                    } else if(rxReference!=null) {
                                        nativeBaseOverride=com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(
                                            if(leg==DialLeg.RX) candidate else rxReference,
                                            if(leg==DialLeg.TX) candidate else base)
                                        if(leg==DialLeg.TX) base=candidate
                                    }
                                    if (ic820ManualDial) diagnose("tracking/dial",
                                        "leg=$leg observed=$acceptedFrequency commanded=$commanded nominal=$candidate")
                                }
                                lastSetTx = null
                                lastSetRx = null
                                return true
                            }
                            return dialFollowState.activeLeg != null
                        }
                        val activeLeg = dialFollowState.activeLeg
                        if (activeLeg != null) {
                            sampleDial(activeLeg)
                        } else if (ic820ManualDial || split && current.satelliteMode) {
                            // SUB is the operator's receive reference. SATL can
                            // move MAIN too; do not mistake that for a TX edit.
                            if (!sampleDial(DialLeg.RX)) sampleDial(DialLeg.TX)
                        } else if (!sampleDial(DialLeg.TX)) {
                            sampleDial(DialLeg.RX)
                        }
                    } else if (!ic820ManualDial || frozen || pollIc820Dial) {
                        dialFollowState = DialFollowState()
                    }
                    // A synchronous UI intent can invalidate this snapshot while a read suspends.
                    if (cycleRevision != tuningRevision.get() || !_state.value.isActive || pendingControls.get()!=0) return@withLock
                    val nominalRx = calculated?.nominalRxHz ?: nativeBaseOverride?.rxHz ?: (transponder.uplinkCenterFrequency()?.let { TransponderMapper.mapUplinkToDownlink(it, transponder) }
                        ?: transponder.downlinkLow)?.plus(offset)
                    val tunePosition = if (mayTune && !frozen) midpointPosition ?: position else position
                    val tuneCalculated = if (tunePosition === position) calculated
                        else calculatorTuning?.frequencies(transponder, tunePosition, offset)
                    val targets = tunePosition.frequencyPlan.targets(base, nominalRx, tuneCalculated)
                    fun planned(raw: Long?, confirmed: Long?, radio: IRadioController?): Long? =
                        if (ft4Coordination.active || raw == null) raw else
                            com.rtbishop.look4sat.core.domain.utility.FrequencyTrackingPolicy.target(
                                raw, confirmed, radio?.trackingResolutionHz ?: 1L)
                    val txBlocked = targets.txHz?.let { !reachable(tx, controlSettings.radioModel, it, false) } == true
                    val rxBlocked = targets.rxHz?.let { !reachable(rx, rxModel, it, true) } == true
                    if (txBlocked) { lastSetTx = null; txEvidence = null }
                    if (rxBlocked) { lastSetRx = null; rxEvidence = null }
                    val warning = listOfNotNull(
                        if (txBlocked) "TX ${targets.txHz} Hz" else null,
                        if (rxBlocked) "RX ${targets.rxHz} Hz" else null
                    ).joinToString().takeIf { it.isNotEmpty() }?.plus(" outside range · retrying")
                    val desiredTx = if (txBlocked || rxBlocked && (presetSingle || tx?.supportsAtomicPair == true && split)) null
                        else planned(targets.txHz, lastSetTx, tx)
                    val desiredRx = if (rxBlocked) null else planned(targets.rxHz, lastSetRx, rx)
                    // The FT4 lease preloads the slot-midpoint frequency. Hold both CAT legs
                    // until the waveform ends so no synthesizer step occurs under modulation.
                    if (mayTune && (budget != null || !ft4Coordination.active) &&
                        (window == null || window != ft4Coordination.reservedWindow) &&
                        !frozen && dialFollowState.activeLeg == null) {
                        lastFt4Slot = window?.nextSlotUtcMillis
                        if(nominalRx!=null && tx?.remoteState?.value?.capabilities?.satelliteProfiles==true &&
                            !tx.updateTrackingBasesForReference(com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(nominalRx,base),
                                current.remoteRadio?.nativeProfileGeneration)) {
                            val latest=tx.remoteState?.value
                            if(latest?.nativeSettingsModified==true && latest.nativeProfileKey==profileKey(latest,transponder) &&
                                latest.nativeProfileGeneration!=current.remoteRadio?.nativeProfileGeneration) {
                                latest.nativeBaseFrequencies?.let { saved ->
                                    nativeBaseOverride=saved;calculatorTuning=null
                                    _state.update { it.copy(txBaseFrequencyHz=saved.txHz,nominalTxFrequencyHz=saved.txHz,
                                        nominalRxFrequencyHz=saved.rxHz,remoteRadio=latest,referenceDirty=false) }
                                }
                            }
                            tuningRevision.incrementAndGet();tuningWake.trySend(Unit);return@withLock
                        }
                        if(cycleRevision!=tuningRevision.get()) return@withLock
                        val txWriteAllowed = current.pttState == PttState.OFF
                        var wroteTx = false
                        var wroteRx = false
                        var attemptedTx = false
                        var attemptedRx = false
                        if (presetSingle && rxBlocked) {
                            // A preset pair has no independent, safely addressable TX VFO.
                            lastSetTx = null
                            txEvidence = null
                        } else if (presetSingle && tx?.isConnected == true) {
                            val ic820ReceiveFirst =
                                controlSettings.radioModel == RadioControlSettings.MODEL_ICOM_IC820 && ft4Coordination.active
                            // Digital preparation owns the final verified pair before
                            // keying. Idle FT4 slots only need the receive correction.
                            val trackingTx = desiredTx.takeUnless { ic820ReceiveFirst }
                            val result = tunePresetHalfDuplex(tx,
                                controlSettings.radioModel == RadioControlSettings.MODEL_ICOM_IC820, desiredRx, trackingTx)
                            if (!result.success || result.ackOnly) { observedTx = null; observedRx = null }
                            if (result.ackOnly) {
                                // Filter echoes against commanded values, but only anchor dial offsets to a readback.
                                lastSetRx = desiredRx
                                if (trackingTx != null) lastSetTx = trackingTx
                            }
                            fun presetEvidence(target: Long, actual: Long?) = RadioTuning(
                                tx.quantizeTrackingFrequency(target), actual, when {
                                    !result.success -> TuningEvidence.UNKNOWN
                                    result.ackOnly -> TuningEvidence.ACK_ONLY
                                    actual == null -> TuningEvidence.HELD
                                    else -> TuningEvidence.CONFIRMED
                                })
                            rxEvidence = desiredRx?.let { presetEvidence(it, result.rxHz) }
                            txEvidence = trackingTx?.let { presetEvidence(it, result.txHz) }
                            result.rxHz?.let {
                                lastSetRx = it; observedRx = it
                                if (ic820ManualDial && nominalRx != null)
                                    rxDialReference = anchor(rxDialReference, nominalRx, it)
                            }
                            result.txHz?.let {
                                lastSetTx = it; observedTx = it
                                if (ic820ManualDial && base != null)
                                    txDialReference = anchor(txDialReference, checkNotNull(base), it)
                            }
                            if (!result.success && budget == null) failTrackingCommand(if (
                                controlSettings.radioModel == RadioControlSettings.MODEL_ICOM_IC820
                            ) "IC-820 CAT frequency pair not applied; see civ/pair/failed diagnostics"
                            else if (tx.supportsAtomicPair) "Yaesu CAT frequency pair not applied; see yaesu diagnostics"
                            else "Preset RX/TX VFO could not be identified or tuned; check the radio preset")
                        } else if (split && tx?.supportsAtomicPair == true && desiredRx != null) {
                            val pair = if (tx.remoteState == null)
                                tx.tuneAndReadTrackingFrequencies(desiredRx, desiredTx) else null
                            val result = if (tx.remoteState != null)
                                tx.setTrackingFrequenciesForReference(desiredRx, desiredTx,current.remoteRadio?.nativeProfileGeneration)
                            else if (pair != null) FrequencyPairResult.APPLIED else FrequencyPairResult.HELD
                            when (result) {
                                FrequencyPairResult.APPLIED -> {
                                    val snapshot = tx.remoteState?.value
                                    observedTx = pair?.txHz ?: snapshot?.txFrequencyHz
                                    observedRx = pair?.rxHz ?: snapshot?.rxFrequencyHz
                                    txEvidence = trackingTarget(tx, desiredTx, false)?.let {
                                        RadioTuning.evaluate(controlSettings.radioModel, it, observedTx, true)
                                    }
                                    rxEvidence = RadioTuning.evaluate(rxModel, checkNotNull(trackingTarget(rx, desiredRx, true)), observedRx, true)
                                    lastSetTx = observedTx.takeIf { txEvidence?.confirmed == true }
                                    lastSetRx = observedRx.takeIf { rxEvidence.confirmed }
                                    wroteTx = lastSetTx != null
                                    wroteRx = lastSetRx != null
                                }
                                FrequencyPairResult.HELD -> {
                                    val evidence = if (tx.remoteState == null) TuningEvidence.UNKNOWN else TuningEvidence.HELD
                                    if (evidence == TuningEvidence.UNKNOWN) { observedTx = null; observedRx = null }
                                    txEvidence = desiredTx?.let { RadioTuning(tx.quantizeTrackingFrequency(it), null, evidence) }
                                    rxEvidence = RadioTuning(tx.quantizeTrackingFrequency(desiredRx), null, evidence)
                                    if (tx.remoteState == null && budget == null)
                                        failTrackingCommand("Atomic RX/TX readback unavailable")
                                }
                                else -> failTrackingCommand("Atomic RX/TX frequency pair was not applied")
                            }
                        } else {
                        if (txWriteAllowed && tx?.isConnected == true && desiredTx != null &&
                            tx.quantizeTrackingFrequency(desiredTx) != lastSetTx) {
                            attemptedTx = true
                            val ok = catAttempt { if (split) tx.setTxVfoFrequency(desiredTx) else tx.setFrequency(desiredTx) }
                            wroteTx = ok
                            if (!ok) {
                                txEvidence = RadioTuning(tx.quantizeTrackingFrequency(desiredTx), null, TuningEvidence.UNKNOWN)
                                lastSetTx = null
                                failTrackingCommand("TX frequency was not acknowledged")
                            }
                        }
                        if (rx?.isConnected == true && rx.supportsFrequencyControl && desiredRx != null &&
                            rx.quantizeTrackingFrequency(desiredRx) != lastSetRx) {
                            if (split && wroteTx && controlSettings.sharedBusCommandDelayMillis > 0L) {
                                delay(controlSettings.sharedBusCommandDelayMillis)
                            }
                            attemptedRx = true
                            val ok = catAttempt { if (split) rx.setWorkingFrequency(desiredRx) else rx.setFrequency(desiredRx) }
                            wroteRx = ok
                            if (!ok) {
                                rxEvidence = RadioTuning(rx.quantizeTrackingFrequency(desiredRx), null, TuningEvidence.UNKNOWN)
                                lastSetRx = null
                                failTrackingCommand("RX frequency was not acknowledged")
                            }
                        }
                        // Read after both writes so a linked VFO cannot silently undo the first one.
                        if (tx != null && desiredTx != null && (attemptedTx || split && attemptedRx)) {
                            val target = tx.quantizeTrackingFrequency(desiredTx)
                            txEvidence = RadioTuning.evaluate(controlSettings.radioModel, target, readTx(), wroteTx || lastSetTx == target)
                            observedTx = txEvidence.observedHz
                            lastSetTx = target.takeIf { txEvidence.confirmed }
                            if (!txEvidence.confirmed) failTrackingCommand("TX frequency not confirmed")
                        }
                        if (rx != null && desiredRx != null && (attemptedRx || split && attemptedTx)) {
                            val target = rx.quantizeTrackingFrequency(desiredRx)
                            rxEvidence = RadioTuning.evaluate(rxModel, target, readRx(), wroteRx || lastSetRx == target)
                            observedRx = rxEvidence.observedHz
                            lastSetRx = target.takeIf { rxEvidence.confirmed }
                            if (!rxEvidence.confirmed) failTrackingCommand("RX frequency not confirmed")
                        }
                        }
                        confirmedNow = (attemptedRx || wroteRx || presetSingle) && rxEvidence?.confirmed == true ||
                            (attemptedTx || wroteTx || presetSingle) && txEvidence?.confirmed == true
                        consecutiveFailures = if ((attemptedTx && txEvidence?.confirmed != true) ||
                            (attemptedRx && rxEvidence?.confirmed != true)) (consecutiveFailures + 1).coerceAtMost(3) else 0
                        // Anchor only to a confirmed write. A dial poll may be a rejected cross-band sample.
                        if (lastSetTx != null && base != null && observedTx != null && wroteTx)
                            txDialReference = anchor(txDialReference, checkNotNull(base), checkNotNull(observedTx))
                        if (lastSetRx != null && nominalRx != null && observedRx != null && wroteRx)
                            rxDialReference = anchor(rxDialReference, nominalRx, checkNotNull(observedRx))
                    }
                    if (cycleRevision != tuningRevision.get()) return@withLock
                    _state.update {
                        it.copy(
                            txConnected = tx?.isConnected == true,
                            rxConnected = rx?.isConnected == true,
                            txBaseFrequencyHz = base,
                            txFrequencyHz = observedTx,
                            rxFrequencyHz = observedRx,
                            txTuning = txEvidence,
                            rxTuning = rxEvidence,
                            rangeWarning = warning,
                            lastTuneMillis = if (confirmedNow)
                                clock.nowMillis() else it.lastTuneMillis,
                            targetTxFrequencyHz = trackingTarget(tx,desiredTx,false),
                            targetRxFrequencyHz = trackingTarget(rx,desiredRx,true),
                            nominalTxFrequencyHz = base,
                            nominalRxFrequencyHz = nominalRx,
                            calculatorLinked=calculatorTuning!=null,
                            txDopplerCorrectionHz = dopplerCorrection(desiredTx, base),
                            rxDopplerCorrectionHz = dopplerCorrection(desiredRx, nominalRx),
                            azimuth = Math.toDegrees(position.azimuth),
                            elevation = Math.toDegrees(position.elevation),
                            distance = position.distance
                        )
                    }
                }
                }
            } catch (cancelled: CancellationException) {
                // Preserve tracking when a transport cancels only its current transaction.
                currentCoroutineContext().ensureActive()
                if (window != null) diagnose("tracking/ft4-window",
                    "slot=${window.nextSlotUtcMillis} finished=${clock.nowMillis()} ${cancelled.message ?: "CAT window expired"}")
                tuningRevision.incrementAndGet()
            } catch (error: java.io.IOException) {
                failTrackingCommand(error.message ?: "CAT I/O error")
                tuningRevision.incrementAndGet()
            }
            val interval = settingsRepo.radioControlSettings.value.let {
                when (it.radioModel) {
                    RadioControlSettings.MODEL_VERO_N76 -> it.n76Options.normalized().pollMillis
                    RadioControlSettings.MODEL_ICOM_IC820 -> 350L
                    else -> 1_000L
                }
            }
            val next = Ft4CatWindow.following(clock.nowMillis())
            val wait = if (!ft4Coordination.active) {
                // Never slow a healthy peer for a single-leg failure.
                if (consecutiveFailures > 1 && lastSetTx == null && lastSetRx == null)
                    interval * (1L shl (consecutiveFailures - 1)) else interval
            } else {
                val untilWindow = next.startUtcMillis - clock.nowMillis()
                if (untilWindow > 0) minOf(interval, untilWindow) else minOf(interval, 100L)
            }
            withTimeoutOrNull(wait) { tuningWake.receive() }
        }
    }

    // ── Other IRadioTrackingService methods ─────────────────────────────────

    override fun stopTracking() {
        txController?.invalidatePendingPttOn()
        trackingJob?.cancel()
        _state.update { it.copy(isActive = false, trackingPhase = TrackingPhase.IDLE) }
        appScope.launch {
            if (hasTransmitClaim) emergencyPttOff()
        }
    }

    override fun setTransponder(transponder: SatRadio) {
        if(txController?.isConnected!=true && rxController?.isConnected!=true) {
            if(_state.value.referenceEditingLocked) {failTrackingCommand(frequencyEditingBlockMessage());return}
            appScope.launch {transmitMutex.withLock {
                if(txController?.isConnected!=true && rxController?.isConnected!=true && !_state.value.referenceEditingLocked) {
                    applyDataToneDefault(transponder)
                    updateSelectedTransponder(transponder,controlDownlinkMode(transponder,controlUplinkMode(transponder)))
                }
            }}
            return
        }
        changeRadioSettings {
            configureTransponder(transponder)
        }
    }

    private suspend fun configureTransponder(transponder: SatRadio) {
            val tx = txController
            val rx = rxController
            var txMode=controlUplinkMode(transponder)
            var rxMode=controlDownlinkMode(transponder,txMode)
            applyDataToneDefault(transponder)
            // Selecting a transponder is also local UI state. Allow it before a
            // radio is connected; startTracking will program the selected mode.
            if (tx?.isConnected != true && rx?.isConnected != true) {
                updateSelectedTransponder(transponder, controlDownlinkMode(transponder,controlUplinkMode(transponder)))
                return
            }
            val split = _state.value.splitMode
            if (split && !radioProfile(settingsRepo.radioControlSettings.value.radioModel).capabilities.singleRadioSplit) {
                updateSelectedTransponder(transponder, rxMode)
                return
            }
            if (tx?.isConnected==true && !selectProfileContext(tx,transponder)) {
                failTrackingCommand("Radio context was not acknowledged");return
            }
            txMode=controlUplinkMode(transponder)
            rxMode=controlDownlinkMode(transponder,txMode)
            val txModeOk: Boolean
            val rxModeOk: Boolean
            if (split) {
                val requestedRx = rxMode
                val requestedTx = txMode
                val modesOk = requestedRx == null && requestedTx == null ||
                    catAttempt { tx?.setSplitModes(requestedRx, requestedTx) == true }
                txModeOk = modesOk
                rxModeOk = modesOk
            } else {
                txModeOk = txMode?.let { mode -> tx == null || catAttempt { tx.setMode(mode) } } ?: true
                rxModeOk = rxMode?.let { mode -> rx == null || !rx.supportsFrequencyControl || catAttempt { rx.setMode(mode) } } ?: true
            }
            val tone = _state.value.ctcssTone.takeIf { txMode.isFmMode() }
            val ctcssOk = if (txMode == null || transponder.uplinkLow == null) true else if (split) {
                tx != null && configureSplitTone(tx,tone,txMode,transponder)
            } else if (tx == null || !tx.isConnected) {
                true
            } else if (tone != null) {
                tx.setCtcssTone(tone) && tx.setCtcssMode(true)
            } else {
                tx.setCtcssMode(false)
            }
            updateSelectedTransponder(transponder, rxMode)
            if (!ctcssOk) warnMode("TX CTCSS not confirmed · PTT blocked")
            if (!txModeOk || !rxModeOk) warnMode("Mode not confirmed · PTT blocked")
    }

    override fun tuneFromCalculator(transponder: SatRadio, tuning: CalculatorTuning) {
        if(userFrequencyEditingBlocked()) {failTrackingCommand(frequencyEditingBlockMessage());return}
        if (tuning.transponderUuid != transponder.uuid || tuning.frequencyHz <= 0 ||
            !DopplerFrequencyCalculator.isLinearTransponder(transponder) || tuning.reference?.valid()==false) return
        if (_state.value.isActive && _state.value.currentPass?.catNum != transponder.catnum) {
            failTrackingCommand("Start tracking the calculator satellite before tuning its radio")
            return
        }
        val editEpoch=manualEpoch.get()
        var orbit: RadioSample? = null
        fun accept() {
            val position = orbit?.position
                ?: if(tuning.anchor==com.rtbishop.look4sat.core.domain.utility.CalculatorFrequencyAnchor.SATELLITE)
                    com.rtbishop.look4sat.core.domain.predict.OrbitalPos() else null
            if(editEpoch!=manualEpoch.get() || userFrequencyEditingBlocked()) return
            position?.let { tuning.frequencies(transponder,it,DopplerFrequencyCalculator.parseOffsetHz(
                settingsRepo.getSatelliteOffset(transponder.catnum ?: 0))) }?.let { pair ->
                persistBaseFrequencies(com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(
                    pair.nominalRxHz,pair.nominalTxHz))
                _state.update {it.copy(txBaseFrequencyHz=pair.nominalTxHz,nominalRxFrequencyHz=pair.nominalRxHz,
                    nominalTxFrequencyHz=pair.nominalTxHz)}
            }
            nativeBaseOverride=null
            calculatorTuning = tuning
            _state.update {it.copy(calculatorLinked=true,referenceDirty=true,calculatorReference=tuning.reference)}
            tuningRevision.incrementAndGet()
            tuningWake.trySend(Unit)
            diagnose("calculator/tune", "anchor=${tuning.anchor} frequencyHz=${tuning.frequencyHz}")
        }
        changeRadioSettings(beforeLock = {
            orbit = _state.value.currentPass?.let { sampleForTransmit(clock.nowMillis()) }
            orbit
        }) {
            if (_state.value.selectedTransponder?.uuid != transponder.uuid) configureTransponder(transponder)
            if (_state.value.selectedTransponder?.uuid == transponder.uuid) accept()
        }
    }

    private fun userFrequencyEditingBlocked():Boolean {
        val current=_state.value
        val remote=txController?.remoteState?.value ?: current.remoteRadio
        return current.frequencyEditingLocked || hasTransmitClaim || manualJob?.isActive==true || remote?.txSource?.let {it!=0}==true ||
            remote?.nativeMenuOpen==true || remote?.profileStore?.busy==true || remote?.handsetMacroStatus?.busy==true || remote?.let { !it.connected || !it.transmitStateKnown }==true
    }

    private fun frequencyEditingBlockMessage(): String {
        val current = _state.value
        val remote = txController?.remoteState?.value ?: current.remoteRadio
        return when {
            current.transmitPreparing || hasTransmitClaim || current.pttState != PttState.OFF ||
                current.catTransmitting || remote?.txSource?.let { it != 0 } == true ->
                "Frequency editing is disabled during transmission"
            remote?.connected == false -> "Radio is not connected"
            !current.catTransmitStateKnown || remote?.transmitStateKnown == false -> "Radio transmit state is unknown"
            remote?.nativeMenuOpen == true -> "Close the radio menu before editing frequency"
            remote?.profileStore?.busy == true -> "Radio profile operation is in progress"
            current.trackingPhase == TrackingPhase.INITIALIZING -> "Radio tracking is initializing"
            else -> "Radio frequency editing is temporarily unavailable"
        }
    }

    private suspend fun refreshCatTransmitState(): Boolean {
        val settings=settingsRepo.radioControlSettings.value
        val radios=listOfNotNull(txController?.takeIf { settings.txRadioAddress.isNotBlank() },
            rxController?.takeIf { !_state.value.splitMode && settings.rxRadioAddress.isNotBlank() })
            .distinct().filter { it.supportsPttReadback }
        if(radios.isEmpty())return true
        val statuses=radios.map { radio ->
            try { if(radio.isConnected) radio.readPttState() else null }
            catch(cancelled:CancellationException) { throw cancelled }
            catch(error:Exception) {
                diagnose("transmit/status",error.message ?: "PTT readback failed",ControlDiagnosticSeverity.ERROR)
                null
            }
        }
        val known=statuses.all {it!=null}
        val transmitting=statuses.any {it==true}
        val unknownMessage="CAT transmit state is unknown; tuning is held"
        _state.update { it.copy(catTransmitStateKnown=known,catTransmitting=transmitting,
            errorMessage=if(!known) unknownMessage else it.errorMessage.takeUnless {message->message==unknownMessage},
            lastCommandError=if(!known) unknownMessage else it.lastCommandError.takeUnless {message->message==unknownMessage}) }
        return known && !transmitting
    }
    private suspend fun authorizeFrequencyEdit(correctionStep:Long=settingsRepo.radioControlSettings.value.l4sCorrectionEditStepHz):Boolean {
        if(!radioProfile(settingsRepo.radioControlSettings.value.radioModel).isL4s)return refreshCatTransmitState()
        val radio=txController ?: return true
        if(!radio.isConnected)return false
        val acknowledged=if(radio.remoteState?.value?.capabilities?.transactionalProfileStore==true) {
            val data=ByteArray(3);data[0]=7;L4sProtocol.put16(data,1,correctionStep.coerceIn(10,1000).toInt()/10*10)
            radio.profileStoreCommand(data)!=null
        } else radio.readWorkingFrequency()!=null
        return acknowledged && !userFrequencyEditingBlocked()
    }

    private fun changeRadioSettings(beforeLock: suspend () -> RadioSample? = { null }, block: suspend () -> Unit) {
        if(userFrequencyEditingBlocked()) {failTrackingCommand(frequencyEditingBlockMessage());return}
        val editEpoch=manualEpoch.get()
        pendingControls.incrementAndGet()
        tuningRevision.incrementAndGet()
        txController?.invalidatePendingPttOn()
        appScope.launch {
            try {
                val catBudget = awaitFt4ControlWindow()
                val orbit = beforeLock()
                withContext(catBudget ?: kotlin.coroutines.EmptyCoroutineContext) {
                transmitMutex.withLock {
                    if(userFrequencyEditingBlocked() || editEpoch!=manualEpoch.get() || orbit?.current?.invoke() == false) {
                        failTrackingCommand(frequencyEditingBlockMessage());return@withLock
                    }
                    if(!authorizeFrequencyEdit() || userFrequencyEditingBlocked() ||
                        editEpoch!=manualEpoch.get()) {
                        failTrackingCommand("Radio rejected frequency editing; no change was queued");return@withLock
                    }
                    if (_state.value.pttState != PttState.OFF) {
                        failTrackingCommand("PTT OFF must be confirmed before changing radio settings")
                        return@withLock
                    }
                    block()
                }
                }
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                failTrackingCommand(cancelled.message ?: "Radio settings update was interrupted")
            } catch (error: Exception) {
                failTrackingCommand(error.message ?: "Radio settings update failed")
            } finally {
                tuningRevision.incrementAndGet()
                pendingControls.decrementAndGet()
            }
        }
    }

    private suspend fun awaitFt4ControlWindow(): Ft4CatBudget? {
        while (ft4Coordination.active) {
            val now = clock.nowMillis()
            val window = Ft4CatWindow.following(now)
            if (window.remainingMillis(now) >= 1_000L && ft4Coordination.reservedWindow != window) return Ft4CatBudget(window, clock)
            delay((window.startUtcMillis - now).coerceIn(10L, 100L))
        }
        return null
    }

    override fun setTxBaseFrequency(frequencyHz: Long) {
        if (frequencyHz <= 0L || _state.value.selectedTransponder?.uplinkLow==null) return
        changeBaseFrequencies { independentBases(frequencyHz) }
    }

    override fun adjustTxBaseFrequency(deltaHz: Long) {
        changeBaseFrequencies {
            val base = _state.value.txBaseFrequencyHz ?: return@changeBaseFrequencies null
            val adjusted = Math.addExact(base, deltaHz)
            if (adjusted > 0L) independentBases(adjusted) else null
        }
    }

    private fun independentBases(txHz:Long?):com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies? {
        val current=_state.value
        val rx=nativeBaseOverride?.rxHz ?: current.nominalRxFrequencyHz ?: current.selectedTransponder?.downlinkLow ?: return null
        return com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(rx,txHz)
    }
    override fun setRxBaseFrequency(frequencyHz:Long) {
        if(frequencyHz<=0) return
        changeBaseFrequencies {
            com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies(frequencyHz,_state.value.txBaseFrequencyHz)
        }
    }

    override fun setBaseFrequencies(bases:com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies) {
        if(bases.rxHz !in 1L..9_999_999_999L || bases.txHz?.let {it !in 1L..9_999_999_999L}==true ||
            bases.txHz!=null && _state.value.selectedTransponder?.uplinkLow==null)return
        changeBaseFrequencies { bases }
    }

    private fun changeBaseFrequencies(value: () -> com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies?) {
        val selected=_state.value.selectedTransponder ?: return
        val editEpoch=manualEpoch.get()
        if(_state.value.referenceEditingLocked) {failTrackingCommand(frequencyEditingBlockMessage());return}
        pendingControls.incrementAndGet()
        tuningRevision.incrementAndGet()
        appScope.launch {
            try {
                var updated=false
                transmitMutex.withLock {
                    if(_state.value.selectedTransponder?.uuid!=selected.uuid) return@withLock
                    if(_state.value.referenceEditingLocked || editEpoch!=manualEpoch.get()) {
                        failTrackingCommand(frequencyEditingBlockMessage())
                        return@withLock
                    }
                    val bases=value() ?: return@withLock
                    check(bases.rxHz in 1L..9_999_999_999L && bases.txHz?.let {it !in 1L..9_999_999_999L}!=true)
                    withContext(settingsDispatcher) { persistBaseFrequencies(bases) }
                    nativeBaseOverride=bases;calculatorTuning=null
                    _state.update {it.copy(txBaseFrequencyHz=bases.txHz,nominalTxFrequencyHz=bases.txHz,
                        nominalRxFrequencyHz=bases.rxHz,calculatorLinked=false,referenceDirty=true,
                        referenceSaveState=com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState.PHONE)}
                    updated=true
                }
                if(updated && txController?.isConnected==true) {
                    val budget=awaitFt4ControlWindow()
                    withContext(budget ?: kotlin.coroutines.EmptyCoroutineContext) {
                        transmitMutex.withLock {
                            if(_state.value.selectedTransponder?.uuid==selected.uuid &&
                                !userFrequencyEditingBlocked() && authorizeFrequencyEdit())
                            syncPendingReference(checkNotNull(txController),selected)
                        }
                    }
                }
                if(updated) tuningWake.trySend(Unit)
            } catch(cancelled:CancellationException) { throw cancelled }
            catch(error:Exception) { failTrackingCommand(error.message ?: "Reference frequencies could not be saved") }
            finally {pendingControls.decrementAndGet();tuningRevision.incrementAndGet()}
        }
    }

    override fun setCtcssTone(toneHz: Double?) {
        changeRadioSettings {
            ctcssExplicit=true
            val tx = txController
            val acknowledged = if (_state.value.splitMode) {
                tx != null && tx.configureTxCtcss(toneHz)
            } else if (toneHz != null) {
                tx?.setCtcssTone(toneHz) == true && tx.setCtcssMode(true)
            } else {
                tx?.setCtcssMode(false) == true
            }
            if (acknowledged) _state.update { it.copy(ctcssTone =
                if (tx?.remoteState?.value?.isN76 == true && it.isActive) tx.remoteState?.value?.txCtcssHz else toneHz,
                referenceDirty=true) }
            else failTrackingCommand("CTCSS command was not acknowledged")
        }
    }

    override fun setMode(txMode: String, rxMode: String) {
        changeRadioSettings {
            val forceFm = settingsRepo.radioControlSettings.value.radioModel == RadioControlSettings.MODEL_VERO_N76
            val appliedTxMode = if (forceFm) "FM" else txMode
            // Satellite CW sessions use USB receive with no automatic audio-pitch
            // frequency correction. Reflect the firmware's effective RX mode.
            val appliedRxMode = if (forceFm) "FM" else if (
                radioProfile(settingsRepo.radioControlSettings.value.radioModel).isL4s &&
                txMode.equals("CW", ignoreCase = true) && rxMode.equals("CW", ignoreCase = true)
            ) "USB" else rxMode
            val split = _state.value.splitMode
            val txOk = if (split) {
                txController?.setSplitModes(appliedRxMode, appliedTxMode) ?: false
            } else {
                txController?.setMode(appliedTxMode) ?: true
            }
            val rxOk = if (split) true else rxController?.takeIf { it.supportsFrequencyControl }
                ?.setMode(appliedRxMode) ?: true
            if (txOk && rxOk) _state.update { it.copy(modeWarning = null, txMode = appliedTxMode, rxMode = appliedRxMode,referenceDirty=true,
                errorMessage=txController?.remoteState?.value?.error, lastCommandError=txController?.remoteState?.value?.error) }
            else {
                warnMode("Radio mode not confirmed · PTT blocked")
                failTrackingCommand("Radio mode command was not acknowledged")
            }
        }
    }

    private fun updateSelectedTransponder(transponder: SatRadio, rxMode: String?) {
        calculatorTuning = null
        nativeBaseOverride=null
        val txCenter = transponder.uplinkCenterFrequency()
        val rxNominal = if (txCenter != null) TransponderMapper.mapUplinkToDownlink(txCenter, transponder)
        else transponder.downlinkLow
        _state.update {
            it.copy(
                selectedTransponder = transponder,
                catModes = modes(transponder), modeWarning = null, rangeWarning = null,
                txBaseFrequencyHz = txCenter,
                nominalTxFrequencyHz = txCenter,
                nominalRxFrequencyHz = rxNominal,
                txMode = controlUplinkMode(transponder),
                rxMode = rxMode,
                errorMessage = txController?.remoteState?.value?.error,
                lastCommandError = txController?.remoteState?.value?.error
            )
        }
        restoreNativeProfile(transponder)
    }

    private fun applyDataToneDefault(transponder: SatRadio) {
        val current=_state.value
        if(current.selectedTransponder?.uuid==transponder.uuid || current.selectedTransponder==null && ctcssExplicit) return
        val saved=txController?.remoteState?.value?.takeIf { it.nativeProfileValid && it.nativeProfileKey==profileKey(it,transponder) }
        val tone=if(saved!=null) saved.nativeSavedTxCtcssHz else transponder.defaultTxCtcssHz()
        ctcssExplicit=saved!=null || tone!=null
        _state.update { it.copy(ctcssTone=tone) }
    }

    private suspend fun configureSplitTone(radio: IRadioController,tone: Double?,mode: String?,transponder:SatRadio): Boolean {
        // New firmware restores the saved native profile on MODE. Missing metadata must not erase it.
        if(mode.isFmMode() && radio.remoteState?.value?.capabilities?.nativeSettings==true && !ctcssExplicit) {
            val saved=radio.remoteState!!.value
            if(!saved.nativeProfileValid || saved.nativeProfileKey=="0".repeat(32) || saved.nativeProfileKey==profileKey(saved,transponder)) return true
            return radio.configureTxCtcss(null)
        }
        return radio.configureTxCtcss(tone)
    }
    private fun nativeProfileMode(transponder: SatRadio): Int? {
        val remote=txController?.remoteState?.value?.takeIf {it.nativeProfileKey==profileKey(it,transponder)} ?: return null
        if (remote.nativeSettingsModified && transponder.uplinkLow == null) {
            // RX-only profiles have no TX mode to infer the receiver from.
            return when (remote.rxMode) {
                "USB" -> 2
                "CW" -> 1
                "NFM" -> 3
                else -> null
            }
        }
        if(remote.nativeSettingsModified && remote.txMode=="CW") {
            if(remote.rxMode=="USB") return 2
            if(remote.rxMode=="CW") return 1
        }
        return remote.nativeSavedMode.takeIf {remote.nativeProfileValid}
    }

    private fun profileKey(remote: com.rtbishop.look4sat.core.domain.repository.RemoteRadioState,transponder:SatRadio):String {
        val pass=_state.value.currentPass
        return if(remote.capabilities?.satelliteProfiles==true && pass!=null && pass.catNum==transponder.catnum)
            com.rtbishop.look4sat.core.domain.repository.radioSatelliteProfileKey(pass.name,transponder.uuid)
        else radioContextKey(transponder.uuid)
    }

    private suspend fun selectProfileContext(radio:IRadioController,transponder:SatRadio):Boolean {
        val remote=radio.remoteState?.value
        // Selecting the same context again would reload Flash and discard a
        // handset-confirmed RX choice that has deliberately not been saved yet.
        if(radioProfile(settingsRepo.radioControlSettings.value.radioModel).isL4s && remote?.connected==true &&
            remote.nativeSettingsModified && remote.nativeProfileKey==profileKey(remote,transponder)) {
            if(_state.value.currentPass==null) restoreNativeProfile(transponder)
            syncPendingReference(radio,transponder)
            return true
        }
        val pass=_state.value.currentPass
        val ok=if(pass!=null && pass.catNum==transponder.catnum) radio.selectSatelliteProfile(pass.name,transponder.uuid)
            else radio.prepareTrackingContext(radioContextKey(transponder.uuid))
        if(ok) {
            restoreNativeProfile(transponder)
            syncPendingReference(radio,transponder)
        }
        return ok
    }

    private suspend fun syncPendingReference(radio:IRadioController,transponder:SatRadio) {
        if(!radioProfile(settingsRepo.radioControlSettings.value.radioModel).isL4s ||
            !settingsRepo.radioBaseFrequenciesPending(transponder.uuid)) return
        val stored=settingsRepo.getRadioBaseFrequencies(transponder.uuid) ?: return
        val bases=if(transponder.uplinkLow==null) stored.copy(txHz=null) else stored
        val pass=_state.value.currentPass?.takeIf {it.catNum==transponder.catnum} ?: return
        val remote=radio.remoteState?.value ?: return
        if(!radio.isConnected || remote.nativeProfileKey!=
            com.rtbishop.look4sat.core.domain.repository.radioSatelliteProfileKey(pass.name,transponder.uuid)) return
        if(remote.capabilities?.persistentBaseFrequencies!=true) {
            _state.update {it.copy(referenceSaveState=com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState.REQUIRES_FIRMWARE)}
            return
        }
        _state.update {it.copy(referenceSaveState=com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState.SAVING)}
        var saved=false
        try {
            saved=radio.saveTrackingBasesForReference(bases,remote.nativeProfileGeneration) &&
                withContext(settingsDispatcher) { settingsRepo.markRadioBaseFrequenciesSynced(transponder.uuid,stored) }
            if(saved) confirmedRadioReference=transponder.uuid to bases
        } finally {
            _state.update {current -> if(current.selectedTransponder?.uuid!=transponder.uuid) current else
                current.copy(referenceSaveState=if(saved) com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState.RADIO
                    else com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState.FAILED) }
        }
    }
    private fun restoreNativeProfile(transponder:SatRadio) {
        val local=savedBaseFrequencies(transponder)
        _state.update {it.copy(referenceSaveState=when {
            local==null -> com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState.IDLE
            confirmedRadioReference==(transponder.uuid to local) -> com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState.RADIO
            else -> com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState.PHONE
        })}
        val remote=txController?.remoteState?.value
            ?.takeIf { it.nativeProfileValid && it.nativeProfileKey==profileKey(it,transponder) }
        nativeBaseOverride=remote?.nativeBaseFrequencies
        if(remote!=null) {
            ctcssExplicit=true
            _state.update { it.copy(ctcssTone=remote.nativeSavedTxCtcssHz,
                txBaseFrequencyHz=if(remote.nativeBaseFrequencies!=null)remote.nativeBaseFrequencies?.txHz else it.txBaseFrequencyHz,
                nominalRxFrequencyHz=remote.nativeBaseFrequencies?.rxHz ?: it.nominalRxFrequencyHz,
                calculatorLinked=false,referenceDirty=false) }
        }
        savedBaseFrequencies(transponder)?.let { bases ->
            nativeBaseOverride=bases
            _state.update { it.copy(txBaseFrequencyHz=bases.txHz,nominalTxFrequencyHz=bases.txHz,
                nominalRxFrequencyHz=bases.rxHz,calculatorLinked=false,calculatorReference=null) }
        }
    }

    private fun savedBaseFrequencies(transponder:SatRadio):com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies? {
        val saved=settingsRepo.getRadioBaseFrequencies(transponder.uuid) ?: return null
        return if(transponder.uplinkLow==null) saved.copy(txHz=null) else saved
    }

    private fun persistBaseFrequencies(bases:com.rtbishop.look4sat.core.domain.repository.RadioBaseFrequencies) {
        val uuid=_state.value.selectedTransponder?.uuid ?: return
        check(settingsRepo.setRadioBaseFrequencies(uuid,bases)) { "Could not save reference frequencies" }
    }
    private fun trackingTarget(radio:IRadioController?,hz:Long?,rx:Boolean):Long? {
        if(hz==null) return null
        val remote=radio?.remoteState?.value ?: return radio?.quantizeTrackingFrequency(hz) ?: hz
        if (!radioProfile(settingsRepo.radioControlSettings.value.radioModel).isL4s) return hz
        if(remote.capabilities?.atomicPair!=true) return hz
        return com.rtbishop.look4sat.core.domain.repository.l4sTrackingTarget(hz,
            if(rx) remote.nativeRxCorrectionHz else remote.nativeTxCorrectionHz,settingsRepo.radioControlSettings.value.l4sDopplerStepHz)
    }

    private fun failTrackingCommand(message: String) {
        diagnose("tracking/command", message, ControlDiagnosticSeverity.ERROR)
        _state.update { it.copy(lastCommandError = message, errorMessage = message) }
    }

    private fun failTrackingInitialization(message: String) {
        diagnose("tracking/initialization", message, ControlDiagnosticSeverity.ERROR)
        _state.update {
            it.copy(
                isActive = false,
                trackingPhase = TrackingPhase.ERROR,
                lastCommandError = message,
                errorMessage = message
            )
        }
    }

    private fun diagnose(
        stage: String,
        message: String,
        severity: ControlDiagnosticSeverity = ControlDiagnosticSeverity.INFO
    ) {
        diagnostics.record(ControlDiagnosticSource.RADIO, stage, message, severity)
    }

    private companion object {
        const val PTT_COMMAND_TIMEOUT_MILLIS = 2_500L
        const val MAX_AUTOMATIC_START_LATENESS_MILLIS = 150L
    }
}

private fun String?.isFmMode(): Boolean = this?.uppercase() in setOf("FM", "FMN", "FM-N", "NFM")


private fun SatRadio.uplinkCenterFrequency(): Long? {
    val low = uplinkLow
    val high = uplinkHigh
    return when {
        low != null && high != null -> (low + high) / 2L
        low != null -> low
        else -> null
    }
}

private fun dopplerCorrection(corrected: Long?, nominal: Long?): Long? =
    if (corrected != null && nominal != null) corrected - nominal else null

internal class RadioCommandLatencyEstimator(
    private val capacity: Int = 32,
    private val fallbackMillis: Long = 350L
) {
    private val samples = ArrayDeque<Long>()

    @Synchronized
    fun record(valueMillis: Long) {
        samples.addLast(valueMillis.coerceAtLeast(0L))
        while (samples.size > capacity) samples.removeFirst()
    }

    @Synchronized
    fun p95WithMargin(): Long {
        if (samples.size < 4) return fallbackMillis
        val sorted = samples.sorted()
        val index = kotlin.math.ceil(sorted.size * 0.95).toInt().coerceIn(1, sorted.size) - 1
        return (sorted[index] + 100L).coerceIn(250L, 1_500L)
    }
}
