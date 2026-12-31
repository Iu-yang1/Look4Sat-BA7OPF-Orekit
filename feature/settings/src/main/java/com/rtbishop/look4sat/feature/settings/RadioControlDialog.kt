/*
 * Look4Sat. Copyright (C) 2019-2026 Arty Bishop and contributors.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.rtbishop.look4sat.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.clickable
import com.rtbishop.look4sat.core.presentation.SettingsSectionTabs
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rtbishop.look4sat.core.domain.model.RadioControlSettings
import com.rtbishop.look4sat.core.domain.model.RadioPttLine
import com.rtbishop.look4sat.core.domain.model.RadioPttMethod
import com.rtbishop.look4sat.core.domain.model.RadioPttSettings
import com.rtbishop.look4sat.core.domain.model.RadioRxEndpoint
import com.rtbishop.look4sat.core.domain.model.RadioLanLogin
import com.rtbishop.look4sat.core.domain.model.RadioProtocolFamily
import com.rtbishop.look4sat.core.domain.model.radioModelDescriptor
import com.rtbishop.look4sat.core.domain.model.parseRadioTcpEndpoint
import com.rtbishop.look4sat.core.domain.model.supportedRadioBaudRates
import com.rtbishop.look4sat.core.presentation.CardButton
import com.rtbishop.look4sat.core.presentation.LocalSpacing
import com.rtbishop.look4sat.core.presentation.R
import com.rtbishop.look4sat.core.presentation.SharedDialog
import com.rtbishop.look4sat.core.presentation.SheetDialogTitle
import com.rtbishop.look4sat.core.presentation.sheetDialogContainerColor
import com.rtbishop.look4sat.core.presentation.sheetDialogShape

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RadioControlDialog(
    initialSettings: RadioControlSettings,
    onDismiss: () -> Unit,
    onSave: (RadioControlSettings) -> Unit,
    frequencyLocked:Boolean=false,
    radioAudioSession: com.rtbishop.look4sat.core.domain.audio.IRadioAudioSession? = null,
    trackingState: com.rtbishop.look4sat.core.domain.repository.RadioTrackingState = com.rtbishop.look4sat.core.domain.repository.RadioTrackingState(),
    onConnect: ((RadioControlSettings) -> Unit)? = null,
    onDisconnect: (() -> Unit)? = null,
    onHandsetAction: (SettingsAction) -> Unit = {},
    audioSettingsForModel: (String)->com.rtbishop.look4sat.core.domain.audio.RadioAudioSettings = {
        if(it==initialSettings.radioModel) initialSettings.radioAudio else com.rtbishop.look4sat.core.domain.audio.RadioAudioSettings()
    }
) {
    val context    = androidx.compose.ui.platform.LocalContext.current
    val padding    = LocalSpacing.current.large
    val enabled    = rememberSaveable { mutableStateOf(initialSettings.enabled) }
    var catPage by rememberSaveable { mutableIntStateOf(0) }
    val pageScrollStates = List(4) { rememberScrollState() }
    var modelSearch by rememberSaveable { mutableStateOf("") }
    var bluetoothTarget by rememberSaveable { mutableStateOf("") }
    var connectAfterSave by remember { mutableStateOf(false) }
    val radioModel = rememberSaveable { mutableStateOf(initialSettings.radioModel) }
    var audioSettings by rememberSaveable(radioModel.value, stateSaver = radioAudioDraftSaver) { mutableStateOf(
        audioSettingsForModel(radioModel.value)) }
    var showAudioSettings by rememberSaveable { mutableStateOf(false) }
    var showHandsetSettings by rememberSaveable { mutableStateOf(false) }
    val audioEditorState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var previousCatTransport by rememberSaveable { mutableStateOf(
        if (initialSettings.radioAudio.networkCat) RadioControlSettings.TRANSPORT_BLUETOOTH else initialSettings.catTransport) }
    val initialBaudRates = radioBaudRates(initialSettings.radioModel)
    val splitMode  = rememberSaveable { mutableStateOf(initialSettings.splitMode) }
    val catRts = rememberSaveable { mutableStateOf(initialSettings.catRts) }
    var pttMethod by rememberSaveable { mutableStateOf(initialSettings.pttMethod) }
    var pttLine by rememberSaveable { mutableStateOf(initialSettings.ptt.line) }
    var pttActiveHigh by rememberSaveable { mutableStateOf(initialSettings.ptt.activeHigh) }
    var pttUsbAddress by rememberSaveable { mutableStateOf(initialSettings.ptt.usbAddress) }
    var voxRelease by rememberSaveable { mutableStateOf(initialSettings.ptt.voxReleaseMillis.toString()) }
    val catDtr = rememberSaveable { mutableStateOf(initialSettings.catDtr) }
    val usbFlow = rememberSaveable { mutableStateOf(initialSettings.usbFlowControl.name) }
    val usbDriver = rememberSaveable {
        mutableStateOf(listOf(initialSettings.txRadioAddress, initialSettings.rxRadioAddress)
            .mapNotNull { address -> address.split(':').takeIf { it.size == 6 }?.last() }
            .firstOrNull { name ->
                com.rtbishop.look4sat.core.domain.control.SerialUsbDriver.entries.any { it.name == name }
            }.orEmpty())
    }
    val duplexMode = rememberSaveable { mutableStateOf(initialSettings.duplexMode) }
    val catTransport = rememberSaveable { mutableStateOf(initialSettings.catTransport) }
    var separateRx by rememberSaveable { mutableStateOf(initialSettings.rxEndpoint != null) }
    var rxModel by rememberSaveable { mutableStateOf(initialSettings.rxEndpoint?.model ?: initialSettings.radioModel) }
    var rxTransport by rememberSaveable { mutableStateOf(initialSettings.rxEndpoint?.transport ?: initialSettings.catTransport) }
    var rxBaud by rememberSaveable { mutableStateOf(initialSettings.rxEndpoint?.baudRate ?: initialSettings.baudRate) }
    var rxCiv by rememberSaveable { mutableStateOf((initialSettings.rxEndpoint?.civAddress ?: initialSettings.civAddress)
        ?.let { "0x%02X".format(it) }.orEmpty()) }
    var rxTcpProtocol by rememberSaveable {
        mutableStateOf(initialSettings.rxEndpoint?.tcpProtocol ?: initialSettings.tcpProtocol)
    }
    var rxAllowTuning by rememberSaveable { mutableStateOf(initialSettings.rxEndpoint?.allowFrequencyWrites ?: true) }
    val effectiveRxTransport = if (separateRx) rxTransport else catTransport.value
    val tcpProtocol = rememberSaveable { mutableStateOf(initialSettings.tcpProtocol) }
    var txLanLogin by remember { mutableStateOf(initialSettings.lanLogin ?: RadioLanLogin("", "")) }
    var rxLanLogin by remember { mutableStateOf(initialSettings.rxEndpoint?.lanLogin ?: RadioLanLogin("", "")) }
    val txAddress  = rememberSaveable { mutableStateOf(initialSettings.txRadioAddress) }
    val rxAddress  = rememberSaveable { mutableStateOf(initialSettings.rxRadioAddress) }
    val initialTxName = initialSettings.txRadioName.takeUnless {
        initialSettings.catTransport == RadioControlSettings.TRANSPORT_TCP
    }.orEmpty()
    val initialRxName = initialSettings.rxRadioName.takeUnless {
        initialSettings.catTransport == RadioControlSettings.TRANSPORT_TCP
    }.orEmpty()
    val txName     = rememberSaveable { mutableStateOf(initialTxName) }
    val rxName     = rememberSaveable { mutableStateOf(initialRxName) }
    val baudRate   = rememberSaveable {
        mutableIntStateOf(initialSettings.baudRate.takeIf { it in initialBaudRates } ?: initialBaudRates.first())
    }
    val dialSettleMillis = rememberSaveable {
        mutableStateOf(initialSettings.dialSettleMillis.toString())
    }
    val linearDialDeadbandHz = rememberSaveable {
        mutableStateOf(initialSettings.linearDialDeadbandHz.toString())
    }
    val fmDialDeadbandHz = rememberSaveable {
        mutableStateOf(initialSettings.fmDialDeadbandHz.toString())
    }
    val l4sDopplerStepHz = rememberSaveable { mutableStateOf(initialSettings.l4sDopplerStepHz.toString()) }
    val l4sCorrectionStepHz = rememberSaveable { mutableStateOf(initialSettings.l4sCorrectionEditStepHz.toString()) }
    val n76BluetoothAudio = rememberSaveable { mutableStateOf(initialSettings.n76BluetoothAudio) }
    var n76Options by remember { mutableStateOf(initialSettings.n76Options) }
    var showN76Options by rememberSaveable { mutableStateOf(false) }
    val sharedBusDelayMillis = rememberSaveable {
        mutableStateOf(initialSettings.sharedBusCommandDelayMillis.toString())
    }
    val initialCivAddress = initialSettings.civAddress
        ?: defaultCivAddress(initialSettings.radioModel)
    val civAddress = rememberSaveable {
        mutableStateOf(initialCivAddress?.let { "0x%02X".format(it) }.orEmpty())
    }
    var rejectedDraft by remember { mutableStateOf<RadioControlSettings?>(null) }
    var configurationErrors by remember { mutableStateOf(emptyList<String>()) }
    val txAddressError = rememberSaveable { mutableStateOf(false) }
    val rxAddressError = rememberSaveable { mutableStateOf(false) }
    val civAddressError = rememberSaveable { mutableStateOf(false) }
    val txAddressByTransport = remember {
        mutableStateMapOf(initialSettings.catTransport to initialSettings.txRadioAddress)
    }
    val rxAddressByTransport = remember {
        mutableStateMapOf(initialSettings.catTransport to initialSettings.rxRadioAddress)
    }
    val txNameByTransport = remember {
        mutableStateMapOf(initialSettings.catTransport to initialTxName)
    }
    val rxNameByTransport = remember {
        mutableStateMapOf(initialSettings.catTransport to initialRxName)
    }
    val selectingFor = rememberSaveable { mutableStateOf("") } // "tx", "rx", or ""
    val pickerTransport = when (selectingFor.value) {
        "ptt" -> RadioControlSettings.TRANSPORT_USB
        "rx" -> effectiveRxTransport
        else -> catTransport.value
    }
    val bluetoothDevicesRevision = remember { mutableIntStateOf(0) }
    val usbDevicesRevision = remember { mutableIntStateOf(0) }
    val txUsbError = remember { mutableStateOf<UsbSelectionError?>(null) }
    val rxUsbError = remember { mutableStateOf<UsbSelectionError?>(null) }
    val usbPermissionDenied = remember { mutableStateOf(false) }
    val pendingUsbSelection = rememberSaveable(saver = pendingUsbSelectionSaver) {
        mutableStateOf<PendingUsbSelection?>(null)
    }
    val usbManager = remember(context) { context.getSystemService(UsbManager::class.java) }
    val usbPermissionAction = remember(context.packageName) {
        "${context.packageName}.USB_CAT_PERMISSION"
    }
    val usbSerialDeviceFormat = stringResource(R.string.rc_usb_cdc_device)
    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        bluetoothDevicesRevision.intValue++
    }

    val applyUsbSelection: (PendingUsbSelection) -> Unit = applySelection@{ pending ->
        val attached = authorizedUsbDevice(usbManager, pending) ?: return@applySelection
        val parsed = parseUsbSerialUiSelector(pending.address) ?: return@applySelection
        val ports = attached.usbSerialPorts(usbManager, parsed.driver)
        val port = ports.firstOrNull {
            it.controlInterfaceId == parsed.controlInterfaceId && it.dataInterfaceId == parsed.dataInterfaceId
        } ?: ports.singleOrNull()
        if (port == null) {
            // Permission can reveal several non-adjacent CDC ports. Show their actual
            // descriptors instead of silently picking one of them.
            usbDevicesRevision.intValue++
            return@applySelection
        }
        val address = (listOf(attached.deviceId, port.controlInterfaceId, port.dataInterfaceId,
            attached.vendorId, attached.productId).map { it.toString() } +
            listOfNotNull(parsed.driver?.name)).joinToString(":")
        val selection = pending.copy(address = address)
        if (selection.target == "ptt") {
            pttUsbAddress = selection.address
            catPage = 2
        } else if (selection.target == "tx") {
            txAddress.value = selection.address
            txName.value = selection.name
            txUsbError.value = null
        } else {
            rxAddress.value = selection.address
            rxName.value = selection.name
            rxUsbError.value = null
        }
        usbPermissionDenied.value = false
        selectingFor.value = ""
    }

    DisposableEffect(context, usbPermissionAction) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                when (intent.action) {
                    usbPermissionAction -> {
                        usbDevicesRevision.intValue++
                        val selection = pendingUsbSelection.value ?: return
                        if (intent.data?.lastPathSegment != selection.token) return
                        if (!selection.accepts(intent.data?.lastPathSegment, selectingFor.value,
                                radioModel.value, pickerTransport == RadioControlSettings.TRANSPORT_USB)) {
                            pendingUsbSelection.value = null
                            return
                        }
                        if (authorizedUsbDevice(usbManager, selection) != null) {
                            applyUsbSelection(selection)
                        } else {
                            usbPermissionDenied.value = true
                        }
                        pendingUsbSelection.value = null
                    }
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> usbDevicesRevision.intValue++
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        usbDevicesRevision.intValue++
                        pendingUsbSelection.value?.let { selection ->
                            if (usbManager.deviceList.values.none(selection::matches)) {
                                pendingUsbSelection.value = null
                                usbPermissionDenied.value = false
                                if (selection.target == "tx") txUsbError.value = UsbSelectionError.DEVICE_MISSING
                                else rxUsbError.value = UsbSelectionError.DEVICE_MISSING
                            }
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(usbPermissionAction)
            addDataScheme("look4sat-usb")
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        usbDevicesRevision.intValue++
        pendingUsbSelection.value?.let { selection ->
            if (!selection.accepts(selection.token, selectingFor.value, radioModel.value,
                    pickerTransport == RadioControlSettings.TRANSPORT_USB)) {
                pendingUsbSelection.value = null
            } else if (authorizedUsbDevice(usbManager, selection) != null) {
                applyUsbSelection(selection)
                pendingUsbSelection.value = null
            }
        }
    }

    val selectDevice: (String) -> Unit = { target ->
        val transport = if (target == "rx") effectiveRxTransport else catTransport.value
        if (target != "ptt" && transport == RadioControlSettings.TRANSPORT_BLUETOOTH) {
            selectingFor.value = ""
            bluetoothTarget = target
        } else {
            selectingFor.value = target
            if (target == "ptt") catPage = 1
            usbPermissionDenied.value = false
        }
    }

    val modelDescriptor = radioModelDescriptor(radioModel.value)
    val isIcom = modelDescriptor.protocolFamily == RadioProtocolFamily.ICOM_CIV
    val isL4s = modelDescriptor.protocolFamily == RadioProtocolFamily.L4S
    val isN76 = modelDescriptor.protocolFamily == RadioProtocolFamily.VERO_GAIA
    val isFtx1 = radioModel.value == RadioControlSettings.MODEL_YAESU_FTX1
    val isVox = catTransport.value == RadioControlSettings.TRANSPORT_VOX
    LaunchedEffect(catTransport.value) {
        val models=com.rtbishop.look4sat.core.domain.model.RadioModelCatalog.modelsForTransport(catTransport.value)
        if (!isVox && radioModel.value !in models) {
            radioModel.value=models.first()
            baudRate.intValue=radioBaudRates(radioModel.value).first()
            defaultCivAddress(radioModel.value)?.let { civAddress.value="0x%02X".format(it) }
            splitMode.value=false
            txAddress.value=""; rxAddress.value=""; txName.value=""; rxName.value=""
        }
    }
    val supportsSatelliteMode = modelDescriptor.capabilities.satelliteMode &&
        !(catTransport.value == RadioControlSettings.TRANSPORT_TCP &&
            tcpProtocol.value == RadioControlSettings.TCP_PROTOCOL_HAMLIB)
    val isSingleRadio = splitMode.value || audioSettings.networkCat || isL4s || isN76 || radioModel.value == RadioControlSettings.MODEL_FLEX_SMARTSDR
    val requiredStopBits = modelDescriptor.serialStopBits

    val baudRates = radioBaudRates(radioModel.value)

    val pairedDevices: List<RadioDeviceUiEntry> = remember(
        pickerTransport,
        selectingFor.value,
        radioModel.value,
        usbSerialDeviceFormat,
        bluetoothDevicesRevision.intValue,
        usbDevicesRevision.intValue,
        usbDriver.value
    ) {
        buildList {
            try {
                if (pickerTransport == RadioControlSettings.TRANSPORT_USB) {
                    usbManager.deviceList.values.forEach { device ->
                        val override = if (isL4s || selectingFor.value == "ptt") null else
                            com.rtbishop.look4sat.core.domain.control.SerialUsbDriver.entries
                                .firstOrNull { it.name == usbDriver.value }
                        val ports = device.usbSerialPorts(usbManager, override)
                        if (ports.isEmpty() && !usbManager.hasPermission(device) &&
                            (0 until device.interfaceCount).any {
                                device.getInterface(it).interfaceClass == 2
                            }) {
                            add(RadioDeviceUiEntry(
                                name = "USB · %04X:%04X".format(device.vendorId, device.productId),
                                address = "${device.deviceId}:0:0:${device.vendorId}:${device.productId}",
                                usbDeviceId = device.deviceId, hasUsbPermission = false))
                        }
                        ports.forEach { port ->
                            val product = runCatching { device.productName }.getOrNull() ?: "USB"
                            val identity = "%04X:%04X".format(device.vendorId, device.productId)
                            val name = usbSerialDeviceFormat.format(
                                product,
                                port.driverName,
                                port.dataInterfaceId,
                                identity
                            )
                            val selectorParts = listOf(
                                device.deviceId,
                                port.controlInterfaceId,
                                port.dataInterfaceId,
                                device.vendorId,
                                device.productId
                            )
                            val selector = (selectorParts.map { it.toString() } +
                                listOfNotNull(override?.name)).joinToString(":")
                            add(
                                RadioDeviceUiEntry(
                                    name = name,
                                    address = selector,
                                    usbDeviceId = device.deviceId,
                                    hasUsbPermission = usbManager.hasPermission(device),
                                    isSupported = port.supportsLineConfiguration(
                                        interfaceCount = device.interfaceCount,
                                        stopBits = requiredStopBits
                                    )
                                )
                            )
                        }
                    }
                    return@buildList
                }
                if (catTransport.value != RadioControlSettings.TRANSPORT_BLUETOOTH) return@buildList
                if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    return@buildList
                }
                val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
                manager.adapter?.bondedDevices?.forEach {
                    add(RadioDeviceUiEntry(it.name ?: "Unknown", it.address ?: ""))
                }
            } catch (_: SecurityException) { }
        }
    }

    val onAccept = accept@{
        if (isVox) {
            onSave(voxControlSettings(initialSettings, enabled.value).copy(
                radioAudio = audioSettings,
                ptt = RadioPttSettings(pttMethod, voxReleaseMillis = voxRelease.toLongOrNull()?.coerceIn(0L, 2_000L) ?: 350L)
            ))
            onDismiss()
            return@accept
        }
        txAddressError.value = false
        rxAddressError.value = false
        civAddressError.value = false
        txUsbError.value = null
        rxUsbError.value = null
        if (enabled.value && catTransport.value == RadioControlSettings.TRANSPORT_TCP) {
            val bothBlank = !isSingleRadio && txAddress.value.isBlank() && rxAddress.value.isBlank()
            txAddressError.value = (isSingleRadio && txAddress.value.isBlank()) || bothBlank ||
                (txAddress.value.isNotBlank() && parseRadioTcpEndpoint(txAddress.value) == null)
        }
        if (enabled.value && !isSingleRadio && effectiveRxTransport == RadioControlSettings.TRANSPORT_TCP) {
            rxAddressError.value = rxAddress.value.isNotBlank() && parseRadioTcpEndpoint(rxAddress.value) == null
        }
        if (enabled.value && catTransport.value == RadioControlSettings.TRANSPORT_USB) {
            val bothBlank = !isSingleRadio && txAddress.value.isBlank() && rxAddress.value.isBlank()
            txUsbError.value = when {
                (isSingleRadio && txAddress.value.isBlank()) || bothBlank -> UsbSelectionError.NOT_SELECTED
                txAddress.value.isBlank() -> null
                else -> validateUsbSelection(usbManager, txAddress.value, requiredStopBits)
            }
        }
        if (enabled.value && effectiveRxTransport == RadioControlSettings.TRANSPORT_USB) {
            rxUsbError.value = when {
                isSingleRadio -> null
                rxAddress.value.isBlank() -> null
                else -> validateUsbSelection(usbManager, rxAddress.value,
                    if (separateRx) radioModelDescriptor(rxModel).serialStopBits else requiredStopBits)
            }
        }
        val parsedCivAddress = if (!isVox && isIcom) parseCivAddress(civAddress.value) else null
        civAddressError.value = !isVox && isIcom &&
            !(catTransport.value == RadioControlSettings.TRANSPORT_TCP &&
                tcpProtocol.value == RadioControlSettings.TCP_PROTOCOL_HAMLIB) &&
            parsedCivAddress == null
        val issues = mutableListOf<String>()
        if (enabled.value) {
            if (txAddressError.value) issues += "TX: " + context.getString(R.string.rc_tcp_address_error)
            if (rxAddressError.value) issues += "RX: " + context.getString(R.string.rc_tcp_address_error)
            if (civAddressError.value) issues += context.getString(R.string.rc_civ_address_error)
            txUsbError.value?.let { issues += "TX: " + context.getString(it.messageResource) }
            rxUsbError.value?.let { issues += "RX: " + context.getString(it.messageResource) }
            if (txAddress.value.isBlank() && (isSingleRadio || rxAddress.value.isBlank()))
                issues += context.getString(R.string.rc_config_device_required)
            val bluetoothAddresses = buildList {
                if (catTransport.value == RadioControlSettings.TRANSPORT_BLUETOOTH) add(txAddress.value)
                if (!isSingleRadio && effectiveRxTransport == RadioControlSettings.TRANSPORT_BLUETOOTH) add(rxAddress.value)
            }
            if (bluetoothAddresses.any { it.isNotBlank() && !android.bluetooth.BluetoothAdapter.checkBluetoothAddress(it) })
                issues += context.getString(R.string.rc_config_bluetooth_address)
            val parsedRxCiv = parseCivAddress(rxCiv)
            val rxDescriptor = radioModelDescriptor(rxModel)
            val sharedCiv = separateRx && catTransport.value == RadioControlSettings.TRANSPORT_USB &&
                effectiveRxTransport == RadioControlSettings.TRANSPORT_USB && isIcom &&
                rxDescriptor.protocolFamily == RadioProtocolFamily.ICOM_CIV &&
                parsedRxCiv != null && parsedRxCiv != parsedCivAddress &&
                rxBaud == baudRate.intValue && rxDescriptor.serialStopBits == requiredStopBits
            if (!isSingleRadio && txAddress.value.isNotBlank() && txAddress.value == rxAddress.value &&
                effectiveRxTransport == catTransport.value && !sharedCiv)
                issues += context.getString(R.string.rc_config_duplicate_device)
            if (!isSingleRadio && separateRx && rxDescriptor.protocolFamily == RadioProtocolFamily.ICOM_CIV &&
                rxTcpProtocol != RadioControlSettings.TCP_PROTOCOL_HAMLIB && parsedRxCiv == null)
                issues += "RX: " + context.getString(R.string.rc_civ_address_error)
        }
        val parsedL4sStep = l4sDopplerStepHz.value.toLongOrNull()
        val correctionStep = l4sCorrectionStepHz.value.toLongOrNull()
        if (enabled.value && isL4s && (parsedL4sStep == null || parsedL4sStep !in 10L..10_000L || parsedL4sStep % 10 != 0L))
            issues += context.getString(R.string.rc_config_doppler_step)
        if (enabled.value && isL4s && (correctionStep == null || correctionStep !in 10L..1000L || correctionStep % 10 != 0L))
            issues += context.getString(R.string.rc_config_correction_step)
        if (enabled.value && (dialSettleMillis.value.toLongOrNull()?.let { it in 0L..10_000L } != true ||
            linearDialDeadbandHz.value.toLongOrNull()?.let { it in 1L..10_000L } != true ||
            fmDialDeadbandHz.value.toLongOrNull()?.let { it in 10L..100_000L } != true ||
            sharedBusDelayMillis.value.toLongOrNull()?.let { it in 0L..2_000L } != true))
            issues += context.getString(R.string.rc_config_timing)
        if (pttMethod == RadioPttMethod.USB_SEPARATE && pttUsbAddress.isBlank()) {
            issues += context.getString(R.string.rc_ptt_select_port)
        }
        if (pttMethod == RadioPttMethod.VOX && voxRelease.toLongOrNull()?.let { it in 0L..2_000L } != true) {
            issues += context.getString(R.string.rc_config_timing)
        }
        val txKenwoodLan = catTransport.value == RadioControlSettings.TRANSPORT_TCP &&
            tcpProtocol.value == RadioControlSettings.TCP_PROTOCOL_KENWOOD_LAN
        val rxKenwoodLan = !isSingleRadio && separateRx && rxTransport == RadioControlSettings.TRANSPORT_TCP &&
            rxTcpProtocol == RadioControlSettings.TCP_PROTOCOL_KENWOOD_LAN
        if (txKenwoodLan && !validKenwoodLogin(radioModel.value, txLanLogin) ||
            rxKenwoodLan && !validKenwoodLogin(rxModel, rxLanLogin)) {
            issues += context.getString(R.string.rc_kenwood_credentials_required)
        }
        val draft = RadioControlSettings(
                enabled        = enabled.value,
                radioModel     = radioModel.value,
                txRadioAddress = txAddress.value,
                rxRadioAddress = if (isSingleRadio) "" else rxAddress.value,
                txRadioName    = if (
                    catTransport.value == RadioControlSettings.TRANSPORT_TCP
                ) "" else txName.value,
                rxRadioName    = if (
                    isSingleRadio || catTransport.value == RadioControlSettings.TRANSPORT_TCP
                ) "" else rxName.value,
                baudRate       = baudRate.intValue,
                catRts         = catRts.value,
                catDtr         = catDtr.value,
                usbFlowControl = com.rtbishop.look4sat.core.domain.control.SerialUsbFlow.valueOf(usbFlow.value),
                splitMode      = splitMode.value || audioSettings.networkCat,
                catTransport   = catTransport.value,
                duplexMode     = if (supportsSatelliteMode) {
                    duplexMode.value
                } else {
                    RadioControlSettings.DUPLEX_MODE_SPLIT
                },
                civAddress     = parsedCivAddress,
                tcpProtocol    = tcpProtocol.value,
                dialSettleMillis = dialSettleMillis.value.toLongOrNull() ?: 1_500L,
                linearDialDeadbandHz = linearDialDeadbandHz.value.toLongOrNull() ?: 20L,
                fmDialDeadbandHz = fmDialDeadbandHz.value.toLongOrNull() ?: 200L,
                sharedBusCommandDelayMillis = sharedBusDelayMillis.value.toLongOrNull() ?: 0L,
                l4sDopplerStepHz = parsedL4sStep ?: 250L,
                l4sCorrectionEditStepHz = correctionStep ?: 10L,
                n76BluetoothAudio = n76BluetoothAudio.value,
                n76Options = n76Options,
                radioAudio = audioSettings,
                ptt = RadioPttSettings(pttMethod, pttUsbAddress, pttLine, pttActiveHigh,
                    voxRelease.toLongOrNull()?.coerceIn(0L, 2_000L) ?: 350L),
                rxEndpoint = if (!isSingleRadio && separateRx) RadioRxEndpoint(
                    rxModel, rxTransport, rxBaud, parseCivAddress(rxCiv),
                    if (rxModel == RadioControlSettings.MODEL_SDR_RIGCTLD) RadioControlSettings.TCP_PROTOCOL_HAMLIB else rxTcpProtocol,
                    rxAllowTuning,
                    rxLanLogin.takeIf { rxKenwoodLan && validKenwoodLogin(rxModel, it) }
                ) else null,
                lanLogin = txLanLogin.takeIf { txKenwoodLan && validKenwoodLogin(radioModel.value, it) }
            )
        if (issues.isEmpty()) {
            if (connectAfterSave && onConnect != null) onConnect(draft)
            else { onSave(draft); onDismiss() }
        } else {
            configurationErrors = issues
            rejectedDraft = draft
        }
    }

    fun applyAudioSettings(value: com.rtbishop.look4sat.core.domain.audio.RadioAudioSettings) {
        val wasWlanCat = audioSettings.networkCat
        audioSettings = value
        if (value.networkCat) {
            if (!wasWlanCat) previousCatTransport = catTransport.value
            // Preserve stored settings; networkCat selects the negotiated Icom WLAN transport.
            catTransport.value = RadioControlSettings.TRANSPORT_TCP
            txAddress.value = "${value.host}:${value.controlPort}"
            splitMode.value = true
            tcpProtocol.value = RadioControlSettings.TCP_PROTOCOL_RAW_CAT
            if (pttMethod == RadioPttMethod.USB_CAT) pttMethod = RadioPttMethod.CAT
        } else if (wasWlanCat) {
            catTransport.value = previousCatTransport
            txAddress.value = txAddressByTransport[previousCatTransport].orEmpty()
            txName.value = txNameByTransport[previousCatTransport].orEmpty()
        }
        showAudioSettings = false
        audioEditorState.removeState(radioModel.value)
    }
    rejectedDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { rejectedDraft = null },
            shape = sheetDialogShape(),
            containerColor = sheetDialogContainerColor(),
            title = { SheetDialogTitle(stringResource(R.string.rc_config_error_title)) },
            text = { Text(configurationErrors.joinToString("\n") + "\n\n" +
                stringResource(R.string.rc_config_error_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    rejectedDraft = null
                    if (connectAfterSave && onConnect != null) onConnect(draft)
                    else { onSave(draft); onDismiss() }
                }) { Text(stringResource(R.string.rc_config_ignore_save)) }
            },
            dismissButton = {
                TextButton(onClick = { rejectedDraft = null }) { Text(stringResource(R.string.rc_config_modify)) }
            }
        )
    }
    val subpageOpen = bluetoothTarget.isNotEmpty() || showAudioSettings || showHandsetSettings
    val networkAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            connectAfterSave = true
            onAccept()
        } else android.widget.Toast.makeText(context, R.string.prefs_net_perm_error, android.widget.Toast.LENGTH_SHORT).show()
    }
    val backToCat = {
        if (showHandsetSettings) showHandsetSettings=false
        else if (showAudioSettings) {
            showAudioSettings = false
            audioEditorState.removeState(radioModel.value)
        } else bluetoothTarget = ""
    }
    androidx.activity.compose.BackHandler(enabled = subpageOpen, onBack = backToCat)
    SharedDialog(
        title = stringResource(when {
            showHandsetSettings -> R.string.handset_settings
            showAudioSettings -> R.string.radio_audio_title
            bluetoothTarget.isNotEmpty() -> R.string.cat_pair_title
            else -> R.string.rc_settings_title
        }),
        onDismissRequest = { if (subpageOpen) backToCat() else onDismiss() },
        onCancel = { if (subpageOpen) backToCat() else onDismiss() },
        cancelText = stringResource(if (subpageOpen) R.string.cat_back else R.string.btn_cancel),
        onAccept = if (!subpageOpen) ({ connectAfterSave = false; onAccept() }) else null
    ) { _ ->
        if (showAudioSettings && radioAudioSession != null) {
            audioEditorState.SaveableStateProvider(radioModel.value) {
                com.rtbishop.look4sat.core.presentation.RadioAudioSettingsContent(
                    audioSettings, radioModel.value, radioAudioSession, ::applyAudioSettings,
                    Modifier.fillMaxHeight(.82f).verticalScroll(rememberScrollState()).padding(horizontal = padding),
                    showTitle = false
                )
            }
        } else if (showHandsetSettings) {
            HandsetSettingsContent(trackingState,
                step=l4sDopplerStepHz.value,onStepChange={l4sDopplerStepHz.value=it},
                correctionStep=l4sCorrectionStepHz.value,onCorrectionStepChange={l4sCorrectionStepHz.value=it},
                onAction=onHandsetAction,
                modifier=Modifier.fillMaxHeight(.82f).verticalScroll(rememberScrollState()).padding(horizontal=padding))
        } else if (bluetoothTarget.isNotEmpty()) {
            Box(Modifier.fillMaxHeight(0.82f)) {
                RadioBluetoothPairing(if (bluetoothTarget == "rx" && separateRx) rxModel else radioModel.value) { address, name ->
                    if (bluetoothTarget == "tx") { txAddress.value = address; txName.value = name }
                    else { rxAddress.value = address; rxName.value = name }
                    bluetoothTarget = ""
                    bluetoothDevicesRevision.intValue++
                }
            }
        } else Column(
            modifier = Modifier.fillMaxHeight(0.82f)
                .padding(horizontal = padding)
        ) {
            val compactHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment     = Alignment.CenterVertically,
                modifier              = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.rc_enable_switch))
                    if (compactHeight) Text(radioModel.value, style = MaterialTheme.typography.labelMedium)
                }
                Switch(checked = enabled.value, onCheckedChange = { enabled.value = it })
            }
            if (!compactHeight) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(radioModel.value, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
            }
            SettingsSectionTabs(
                listOf(R.string.cat_page_radio, R.string.cat_page_connection, R.string.cat_page_ptt, R.string.cat_page_advanced)
                    .map { stringResource(it) }, catPage,
                onSelect = { catPage = it; selectingFor.value = "" }
            )
            Column(Modifier.weight(1f).verticalScroll(pageScrollStates[catPage])) {
            if (catPage == 0) {
            // Radio model — FlowRow so chips wrap on small screens
            Text(
                text       = stringResource(R.string.rc_radio_model),
                fontWeight = FontWeight.Medium,
                color      = androidx.compose.material3.MaterialTheme.colorScheme.primary
            )
            OutlinedTextField(value = modelSearch, onValueChange = { modelSearch = it },
                label = { Text(stringResource(R.string.cat_model_search)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                com.rtbishop.look4sat.core.domain.model.RadioModelCatalog.supportedModels.filter { it.contains(modelSearch, ignoreCase = true) }.forEach { model ->
                    FilterChip(
                        selected = radioModel.value == model,
                        onClick  = {
                            val oldDefaultAddress = defaultCivAddress(radioModel.value)
                            val currentAddress = parseCivAddress(civAddress.value)
                            val modelChanged = radioModel.value != model
                            radioModel.value = model
                            if (catTransport.value !in radioControlTransports(model)) {
                                catTransport.value = radioControlTransports(model).first()
                                txAddress.value = txAddressByTransport[catTransport.value].orEmpty()
                                txName.value = txNameByTransport[catTransport.value].orEmpty()
                            }
                            if (model == RadioControlSettings.MODEL_VERO_N76) splitMode.value = true
                            if (radioModelDescriptor(model).protocolFamily == RadioProtocolFamily.L4S ||
                                model == RadioControlSettings.MODEL_YAESU_FTX1) {
                                splitMode.value = true
                            }
                            if (radioModelDescriptor(model).protocolFamily == RadioProtocolFamily.L4S) {
                                if (catTransport.value != RadioControlSettings.TRANSPORT_USB) {
                                    txAddressByTransport[catTransport.value] = txAddress.value
                                    txNameByTransport[catTransport.value] = txName.value
                                    catTransport.value = RadioControlSettings.TRANSPORT_USB
                                    txAddress.value = txAddressByTransport[RadioControlSettings.TRANSPORT_USB].orEmpty()
                                    txName.value = txNameByTransport[RadioControlSettings.TRANSPORT_USB].orEmpty()
                                }
                            }
                            val newCapabilities = radioModelDescriptor(model).capabilities
                            if (!newCapabilities.satelliteMode) {
                                duplexMode.value = RadioControlSettings.DUPLEX_MODE_SPLIT
                            }
                            val modelRates = radioBaudRates(model)
                            if ((modelChanged && model in setOf(RadioControlSettings.MODEL_ICOM_IC820,RadioControlSettings.MODEL_YAESU_FTX1)) || baudRate.intValue !in modelRates) {
                                baudRate.intValue = modelRates.first()
                            }
                            if (
                                oldDefaultAddress == null || currentAddress == oldDefaultAddress ||
                                currentAddress == null
                            ) {
                                defaultCivAddress(model)?.let { civAddress.value = "0x%02X".format(it) }
                            }
                            civAddressError.value = false
                            txUsbError.value = null
                            rxUsbError.value = null
                        },
                        label    = { Text(model, fontSize = 12.sp) },
                        enabled  = enabled.value
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))

            // Single-radio duplex control for Icom split or dedicated satellite mode.
            if (radioModel.value == RadioControlSettings.MODEL_ICOM_IC820) {
                Text(
                    text = stringResource(R.string.rc_ic820_limits),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
            }
            if (!audioSettings.networkCat && !isL4s && !isN76) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment     = Alignment.CenterVertically,
                    modifier              = Modifier.fillMaxWidth()
                ) {
                    Text(
                        stringResource(R.string.rc_split_mode),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked         = splitMode.value,
                        onCheckedChange = { splitMode.value = it },
                        enabled         = enabled.value
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            if (isSingleRadio && !modelDescriptor.capabilities.singleRadioSplit &&
                radioModel.value != RadioControlSettings.MODEL_ICOM_IC820) {
                Text(stringResource(R.string.rc_manual_half_duplex), style = MaterialTheme.typography.bodySmall)
            }
            if (isSingleRadio && supportsSatelliteMode) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        stringResource(R.string.rc_satellite_mode),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = duplexMode.value == RadioControlSettings.DUPLEX_MODE_SATELLITE,
                        onCheckedChange = { enabled ->
                            duplexMode.value = if (enabled) {
                                RadioControlSettings.DUPLEX_MODE_SATELLITE
                            } else {
                                RadioControlSettings.DUPLEX_MODE_SPLIT
                            }
                        },
                        enabled = enabled.value
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            }
            if (catPage == 1) {
            Text(stringResource(R.string.rc_cat_transport), fontWeight = FontWeight.Medium)
            if(radioAudioSession!=null) OutlinedButton(onClick={ showAudioSettings=true }) {
                Text(stringResource(R.string.radio_audio_title))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (radioModel.value == RadioControlSettings.MODEL_ICOM_IC705 && radioAudioSession != null) {
                    FilterChip(
                        selected = audioSettings.networkCat,
                        onClick = {
                            if (!audioSettings.networkCat) {
                                previousCatTransport = catTransport.value
                                txAddressByTransport[catTransport.value] = txAddress.value
                                txNameByTransport[catTransport.value] = txName.value
                            }
                            applyAudioSettings(audioSettings.copy(
                                backend = com.rtbishop.look4sat.core.domain.audio.RadioAudioBackend.ICOM_WLAN,
                                networkCat = true))
                            showAudioSettings = true
                        },
                        label = { Text(stringResource(R.string.cat_ic705_wlan), fontSize = 12.sp) },
                        enabled = enabled.value
                    )
                }
                radioControlTransports(radioModel.value).forEach { transport ->
                    FilterChip(
                        selected = catTransport.value == transport && !audioSettings.networkCat,
                        onClick = {
                            if (!audioSettings.networkCat) {
                                txAddressByTransport[catTransport.value] = txAddress.value
                                rxAddressByTransport[catTransport.value] = rxAddress.value
                                txNameByTransport[catTransport.value] = txName.value
                                rxNameByTransport[catTransport.value] = rxName.value
                            }
                            audioSettings = audioSettings.copy(networkCat = false)
                            catTransport.value = transport
                            if (transport == RadioControlSettings.TRANSPORT_VOX) {
                                pttMethod = RadioPttMethod.VOX
                            } else if (transport != RadioControlSettings.TRANSPORT_USB && pttMethod == RadioPttMethod.USB_CAT) {
                                pttMethod = RadioPttMethod.CAT
                            }
                            txAddress.value = txAddressByTransport[transport].orEmpty()
                            rxAddress.value = rxAddressByTransport[transport].orEmpty()
                            txName.value = txNameByTransport[transport].orEmpty()
                            rxName.value = rxNameByTransport[transport].orEmpty()
                            txAddressError.value = false
                            rxAddressError.value = false
                            txUsbError.value = null
                            rxUsbError.value = null
                            usbPermissionDenied.value = false
                            selectingFor.value = ""
                        },
                        label = { Text(if (transport == RadioControlSettings.TRANSPORT_VOX)
                            stringResource(R.string.rc_ptt_no_cat) else transport, fontSize = 12.sp) },
                        enabled = enabled.value || transport == RadioControlSettings.TRANSPORT_VOX
                    )
                }
            }
            if (catTransport.value == RadioControlSettings.TRANSPORT_TCP && !audioSettings.networkCat) {
                Text(stringResource(R.string.rc_tcp_protocol), fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RadioControlSettings.tcpProtocolsFor(radioModel.value).forEach { protocol ->
                        FilterChip(
                            selected = tcpProtocol.value == protocol,
                            onClick = { tcpProtocol.value = protocol },
                            label = {
                                Text(
                                    stringResource(
                                        tcpProtocolLabel(protocol)
                                    ),
                                    fontSize = 12.sp
                                )
                            },
                            enabled = enabled.value
                        )
                    }
                }
            }
            if (catTransport.value == RadioControlSettings.TRANSPORT_TCP &&
                tcpProtocol.value == RadioControlSettings.TCP_PROTOCOL_KENWOOD_LAN) {
                KenwoodLanFields(radioModel.value, txLanLogin) { txLanLogin = it }
            }
            if (isFtx1) Text(
                stringResource(
                    if (catTransport.value == RadioControlSettings.TRANSPORT_BLUETOOTH) {
                        R.string.rc_ftx1_bluetooth_hint
                    } else R.string.rc_ftx1_usb_hint
                ),
                style = MaterialTheme.typography.bodySmall
            )
            if (isN76) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.rc_n76_bluetooth_audio), modifier = Modifier.weight(1f))
                    Switch(checked = n76BluetoothAudio.value, onCheckedChange = { n76BluetoothAudio.value = it },
                        enabled = enabled.value && !frequencyLocked)
                }
                OutlinedButton(onClick = { showN76Options = true }, modifier = Modifier.fillMaxWidth(), enabled = enabled.value && !frequencyLocked) {
                    Text(stringResource(R.string.rc_n76_options))
                }
            }
            if (
                isIcom &&
                !(catTransport.value == RadioControlSettings.TRANSPORT_TCP &&
                    tcpProtocol.value == RadioControlSettings.TCP_PROTOCOL_HAMLIB)
            ) {
                OutlinedTextField(
                    value = civAddress.value,
                    onValueChange = {
                        civAddress.value = it
                        civAddressError.value = false
                    },
                    label = { Text(stringResource(R.string.rc_civ_address)) },
                    supportingText = if (civAddressError.value) {
                        { Text(stringResource(R.string.rc_civ_address_error)) }
                    } else null,
                    isError = civAddressError.value,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled.value
                )
                Spacer(modifier = Modifier.height(6.dp))
            }

            // TX radio (the sole CAT connection in single-radio duplex mode).
            val txLabel = stringResource(when {
                isL4s -> R.string.rc_l4s_radio
                isSingleRadio -> R.string.rc_single_radio
                else -> R.string.rc_tx_radio
            })
            Text(txLabel, fontWeight = FontWeight.Medium)
            if (audioSettings.networkCat) {
                Text("${audioSettings.host}:${audioSettings.controlPort}")
            } else if (catTransport.value == RadioControlSettings.TRANSPORT_TCP) {
                OutlinedTextField(
                    value = txAddress.value,
                    onValueChange = {
                        txAddress.value = it
                        txAddressError.value = false
                    },
                    label = { Text(stringResource(R.string.rc_tx_tcp_address)) },
                    singleLine = true,
                    isError = txAddressError.value,
                    supportingText = if (txAddressError.value) {
                        { Text(stringResource(R.string.rc_tcp_address_error)) }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled.value
                )
            } else {
                if (txAddress.value.isNotBlank()) {
                    Text("${txName.value} — ${txAddress.value}", fontSize = 13.sp)
                }
                CardButton(
                    onClick  = { selectDevice("tx") },
                    text     = stringResource(if (isSingleRadio) R.string.rc_select_device else R.string.rc_select_tx_device),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            txUsbError.value?.takeIf {
                catTransport.value == RadioControlSettings.TRANSPORT_USB
            }?.let { error ->
                Text(
                    text = stringResource(error.messageResource),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(modifier = Modifier.height(6.dp))

            // RX Radio (hidden in split mode — the same radio handles both)
            if (!isSingleRadio) {
                Text(stringResource(R.string.rc_rx_radio), fontWeight = FontWeight.Medium)
                FilterChip(
                    selected = separateRx,
                    onClick = {
                        separateRx = !separateRx
                        if (separateRx) {
                            rxModel = radioModel.value
                            rxTransport = catTransport.value
                            rxBaud = baudRate.intValue
                            rxCiv = civAddress.value
                            rxTcpProtocol = tcpProtocol.value
                        }
                        selectingFor.value = ""
                    },
                    label = { Text(stringResource(R.string.rc_independent_rx_cat)) }
                )
                if (separateRx) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RadioControlSettings.SUPPORTED_TRANSPORTS.filter { it != RadioControlSettings.TRANSPORT_VOX }.forEach { transport ->
                            FilterChip(selected = rxTransport == transport, onClick = {
                                if (rxTransport != transport) {
                                    rxTransport = transport
                                    rxAddress.value = ""
                                    rxName.value = ""
                                    selectingFor.value = ""
                                    val models = com.rtbishop.look4sat.core.domain.model.RadioModelCatalog.modelsForTransport(transport, receive = true)
                                    if (rxModel !in models) {
                                        rxModel = models.first()
                                        rxBaud = radioBaudRates(rxModel).first()
                                        rxCiv = defaultCivAddress(rxModel)?.let { "0x%02X".format(it) }.orEmpty()
                                    }
                                }
                            }, label = { Text(transport) })
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        com.rtbishop.look4sat.core.domain.model.RadioModelCatalog.modelsForTransport(rxTransport, receive = true)
                            .filter { it != RadioControlSettings.MODEL_VERO_N76 && it != RadioControlSettings.MODEL_QUANSHENG_UVK1 &&
                                it != RadioControlSettings.MODEL_QUANSHENG_UVK5V3 && it != RadioControlSettings.MODEL_FLEX_SMARTSDR }
                            .forEach { model ->
                                FilterChip(selected = rxModel == model, onClick = {
                                    rxModel = model
                                    if (rxTcpProtocol !in RadioControlSettings.tcpProtocolsFor(model)) {
                                        rxTcpProtocol = RadioControlSettings.TCP_PROTOCOL_RAW_CAT
                                    }
                                    rxBaud = radioBaudRates(model).first()
                                    rxCiv = defaultCivAddress(model)?.let { "0x%02X".format(it) }.orEmpty()
                                    selectingFor.value = ""
                                }, label = { Text(model) })
                            }
                    }
                    if (rxModel == RadioControlSettings.MODEL_SDR_RIGCTLD) {
                        FilterChip(selected = !rxAllowTuning, onClick = { rxAllowTuning = !rxAllowTuning },
                            label = { Text(stringResource(R.string.rc_sdr_read_only)) })
                    } else if (rxTransport == RadioControlSettings.TRANSPORT_TCP) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            RadioControlSettings.tcpProtocolsFor(rxModel).forEach { protocol ->
                                FilterChip(selected = rxTcpProtocol == protocol, onClick = { rxTcpProtocol = protocol },
                                    label = { Text(stringResource(tcpProtocolLabel(protocol))) })
                            }
                        }
                        if (rxTcpProtocol == RadioControlSettings.TCP_PROTOCOL_KENWOOD_LAN) {
                            KenwoodLanFields(rxModel, rxLanLogin) { rxLanLogin = it }
                        }
                    }
                    if (rxModel != RadioControlSettings.MODEL_SDR_RIGCTLD &&
                        (rxTransport != RadioControlSettings.TRANSPORT_TCP ||
                        rxTcpProtocol != RadioControlSettings.TCP_PROTOCOL_HAMLIB)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            radioBaudRates(rxModel).forEach { rate ->
                                FilterChip(selected = rxBaud == rate, onClick = { rxBaud = rate },
                                    label = { Text(rate.toString()) })
                            }
                        }
                        if (defaultCivAddress(rxModel) != null) {
                            OutlinedTextField(value = rxCiv, onValueChange = { rxCiv = it },
                                label = { Text(stringResource(R.string.rc_civ_address)) }, singleLine = true)
                        }
                    }
                }
                if (effectiveRxTransport == RadioControlSettings.TRANSPORT_TCP) {
                    OutlinedTextField(
                        value = rxAddress.value,
                        onValueChange = {
                            rxAddress.value = it
                            rxAddressError.value = false
                        },
                        label = { Text(stringResource(R.string.rc_rx_tcp_address)) },
                        singleLine = true,
                        isError = rxAddressError.value,
                        supportingText = if (rxAddressError.value) {
                            { Text(stringResource(R.string.rc_tcp_address_error)) }
                        } else null,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = enabled.value
                    )
                } else {
                    if (rxAddress.value.isNotBlank()) {
                        Text("${rxName.value} — ${rxAddress.value}", fontSize = 13.sp)
                    }
                    CardButton(
                        onClick  = { selectDevice("rx") },
                        text     = stringResource(R.string.rc_select_rx_device),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                rxUsbError.value?.takeIf {
                    effectiveRxTransport == RadioControlSettings.TRANSPORT_USB
                }?.let { error ->
                    Text(
                        text = stringResource(error.messageResource),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            // Paired device picker (inline, shown while selecting)
            if (selectingFor.value.isNotBlank()) {
                Text(
                    text       = stringResource(R.string.rc_paired_devices),
                    fontWeight = FontWeight.Medium,
                    color      = androidx.compose.material3.MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(2.dp))
                if (pairedDevices.isEmpty()) {
                    Text(
                        stringResource(R.string.rc_no_paired_devices),
                        fontSize = 13.sp
                    )
                } else {
                    pairedDevices.forEach { entry ->
                        androidx.compose.material3.Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = entry.isSupported) {
                                    if (pickerTransport == RadioControlSettings.TRANSPORT_USB) {
                                        val device = usbManager.deviceList.values.firstOrNull {
                                            it.deviceId == entry.usbDeviceId
                                        }
                                        if (device == null) {
                                            if (selectingFor.value == "tx") {
                                                txUsbError.value = UsbSelectionError.DEVICE_MISSING
                                            } else {
                                                rxUsbError.value = UsbSelectionError.DEVICE_MISSING
                                            }
                                            usbDevicesRevision.intValue++
                                            return@clickable
                                        }
                                        val selection = PendingUsbSelection(
                                            selectingFor.value,
                                            entry.name,
                                            entry.address,
                                            radioModel.value
                                        )
                                        if (!usbManager.hasPermission(device)) {
                                            pendingUsbSelection.value = selection
                                            usbPermissionDenied.value = false
                                            try {
                                                usbManager.requestPermission(device,
                                                    usbPermissionIntent(context, usbPermissionAction, selection))
                                            } catch (_: RuntimeException) {
                                                pendingUsbSelection.value = null
                                                usbPermissionDenied.value = true
                                            }
                                            return@clickable
                                        }
                                        applyUsbSelection(selection)
                                    } else {
                                        if (selectingFor.value == "tx") {
                                            txAddress.value = entry.address
                                            txName.value = entry.name
                                        } else {
                                            rxAddress.value = entry.address
                                            rxName.value = entry.name
                                        }
                                        selectingFor.value = ""
                                    }
                                }
                                .padding(vertical = 4.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = entry.name,
                                        modifier = Modifier.weight(1f),
                                        color = if (entry.isSupported) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                    Text(entry.address, fontSize = 12.sp)
                                }
                                if (!entry.isSupported) {
                                    Text(
                                        stringResource(R.string.rc_usb_port_incompatible),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                } else if (
                                    catTransport.value == RadioControlSettings.TRANSPORT_USB &&
                                    !entry.hasUsbPermission
                                ) {
                                    Text(
                                        stringResource(R.string.rc_usb_permission_tap),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
                if (
                    catTransport.value == RadioControlSettings.TRANSPORT_USB &&
                    usbPermissionDenied.value
                ) {
                    Text(
                        stringResource(R.string.rc_usb_permission_denied),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }


                Text(stringResource(R.string.cat_connection_status), style = MaterialTheme.typography.titleSmall)
                Text("TX: " + stringResource(if (trackingState.txConnected) R.string.cat_connected else R.string.cat_disconnected))
                if (!isSingleRadio) Text("RX: " + stringResource(if (trackingState.rxConnected) R.string.cat_connected else R.string.cat_disconnected))
                trackingState.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (onConnect != null) Button(onClick = {
                    if (audioSettings.networkCat && Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) !=
                            PackageManager.PERMISSION_GRANTED) {
                        networkAccess.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                    } else {
                        connectAfterSave = true
                        onAccept()
                    }
                },
                    enabled = enabled.value && !frequencyLocked && !trackingState.commandBusy,
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cat_save_connect)) }
                if (onDisconnect != null && (trackingState.txConnected || trackingState.rxConnected)) {
                    OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.cat_disconnect))
                    }
                }
            }
            if (catPage == 2) {
            Text(stringResource(R.string.rc_ptt_method), fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val methods = mapOf(
                    RadioPttMethod.CAT to R.string.rc_ptt_cat,
                    RadioPttMethod.USB_CAT to R.string.rc_ptt_same_port,
                    RadioPttMethod.USB_SEPARATE to R.string.rc_ptt_separate_port,
                    RadioPttMethod.VOX to R.string.rc_ptt_vox,
                    RadioPttMethod.RECEIVE_ONLY to R.string.rc_ptt_receive_only
                )
                methods.forEach { (method, label) ->
                    val available = when (method) {
                        RadioPttMethod.CAT -> !isVox && modelDescriptor.capabilities.ptt
                        RadioPttMethod.USB_CAT -> catTransport.value == RadioControlSettings.TRANSPORT_USB &&
                            !isL4s && usbFlow.value == "NONE"
                        RadioPttMethod.USB_SEPARATE -> !isVox
                        else -> true
                    }
                    FilterChip(
                        selected = pttMethod == method,
                        enabled = available,
                        onClick = { pttMethod = method; selectingFor.value = "" },
                        label = { Text(stringResource(label)) }
                    )
                }
            }
            if (pttMethod == RadioPttMethod.USB_CAT || pttMethod == RadioPttMethod.USB_SEPARATE) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RadioPttLine.entries.forEach { line ->
                        FilterChip(selected = pttLine == line, onClick = { pttLine = line }, label = { Text(line.name) })
                    }
                    FilterChip(selected = pttActiveHigh, onClick = { pttActiveHigh = true },
                        label = { Text(stringResource(R.string.rc_ptt_active_high)) })
                    FilterChip(selected = !pttActiveHigh, onClick = { pttActiveHigh = false },
                        label = { Text(stringResource(R.string.rc_ptt_active_low)) })
                }
                if (pttMethod == RadioPttMethod.USB_SEPARATE) {
                    OutlinedButton(onClick = { selectDevice("ptt") }) {
                        Text(stringResource(R.string.rc_ptt_select_port))
                    }
                    if (pttUsbAddress.isNotBlank()) Text(pairedDevices.firstOrNull { it.address == pttUsbAddress }?.name ?: pttUsbAddress)
                }
            }
            if (pttMethod == RadioPttMethod.VOX) {
                OutlinedTextField(value = voxRelease, onValueChange = { voxRelease = it },
                    label = { Text(stringResource(R.string.rc_ptt_vox_release)) }, singleLine = true)
            }
            }
            if (catPage == 3 && !isVox) {
            if(isL4s) {
                OutlinedButton(onClick={showHandsetSettings=true},modifier=Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.handset_settings))
                }
            }
            if (catTransport.value != RadioControlSettings.TRANSPORT_TCP && !isN76 &&
                !(isFtx1 && catTransport.value == RadioControlSettings.TRANSPORT_BLUETOOTH)) {
                // Baud rate belongs to the local serial link. TCP bridges/rigctld own their serial settings.
                Text(stringResource(R.string.rc_baud_rate), fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    baudRates.forEach { rate ->
                        FilterChip(
                            selected = rate == baudRate.intValue,
                            onClick  = { baudRate.intValue = rate },
                            label    = { Text(rate.toString(), fontSize = 12.sp) },
                            enabled  = enabled.value
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
            if (catTransport.value == RadioControlSettings.TRANSPORT_USB && !isL4s && !isN76) {
                Text(stringResource(R.string.usb_driver), fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = usbDriver.value.isEmpty(), onClick = { usbDriver.value = "" },
                        label = { Text(stringResource(R.string.usb_driver_auto)) })
                    com.rtbishop.look4sat.core.domain.control.SerialUsbDriver.entries.forEach { driver ->
                        FilterChip(selected = usbDriver.value == driver.name,
                            onClick = { usbDriver.value = driver.name },
                            label = { Text(driver.displayName) })
                    }
                }
                Text(stringResource(R.string.usb_flow_control), fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.rtbishop.look4sat.core.domain.control.SerialUsbFlow.entries.forEach { flow ->
                        FilterChip(selected = usbFlow.value == flow.name,
                            onClick = { usbFlow.value = flow.name },
                            label = { Text(when (flow) {
                                com.rtbishop.look4sat.core.domain.control.SerialUsbFlow.NONE ->
                                    stringResource(R.string.usb_flow_none)
                                com.rtbishop.look4sat.core.domain.control.SerialUsbFlow.RTS_CTS -> "RTS / CTS"
                                com.rtbishop.look4sat.core.domain.control.SerialUsbFlow.DTR_DSR -> "DTR / DSR"
                            }) })
                    }
                }
                Text("USB CAT RTS / DTR", fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = catRts.value,
                        onClick = { catRts.value = !catRts.value },
                        label = { Text("RTS") },
                        enabled = enabled.value && usbFlow.value != "RTS_CTS"
                    )
                    FilterChip(
                        selected = catDtr.value,
                        onClick = { catDtr.value = !catDtr.value },
                        label = { Text("DTR") },
                        enabled = enabled.value && usbFlow.value != "DTR_DSR"
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
            Text(stringResource(R.string.rc_dial_follow), fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = dialSettleMillis.value,
                    onValueChange = { dialSettleMillis.value = it },
                    label = { Text(stringResource(R.string.rc_dial_settle_ms)) },
                    singleLine = true,
                    enabled = enabled.value,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = sharedBusDelayMillis.value,
                    onValueChange = { sharedBusDelayMillis.value = it },
                    label = { Text(stringResource(R.string.rc_shared_bus_delay_ms)) },
                    singleLine = true,
                    enabled = enabled.value,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = linearDialDeadbandHz.value,
                    onValueChange = { linearDialDeadbandHz.value = it },
                    label = { Text(stringResource(R.string.rc_linear_deadband_hz)) },
                    singleLine = true,
                    enabled = enabled.value,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = fmDialDeadbandHz.value,
                    onValueChange = { fmDialDeadbandHz.value = it },
                    label = { Text(stringResource(R.string.rc_fm_deadband_hz)) },
                    singleLine = true,
                    enabled = enabled.value,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            }
            Spacer(Modifier.height(24.dp))
            }
        }
    }
    if (showN76Options) {
        val container = (context.applicationContext as com.rtbishop.look4sat.core.domain.repository.IContainerProvider).getMainContainer()
        val inputs by container.audioHub.inputDevices.collectAsState()
        N76OptionsDialog(n76Options, n76BluetoothAudio.value, inputs,
            onSave = { n76Options = it }, onDismiss = { showN76Options = false })
    }
}

private fun radioBaudRates(model: String): List<Int> = supportedRadioBaudRates(model)

private fun defaultCivAddress(model: String): Int? = radioModelDescriptor(model).defaultCivAddress

private fun parseCivAddress(value: String): Int? {
    val text = value.trim()
    val parsed = if (text.startsWith("0x", ignoreCase = true)) {
        text.substring(2).toIntOrNull(16)
    } else {
        text.toIntOrNull()
    }
    return parsed?.takeIf { it in 0..0xFF }
}

internal data class UsbSerialUiPort(
    val driverName: String,
    val controlInterfaceId: Int,
    val dataInterfaceId: Int,
    val portIndex: Int
) {
    fun supportsLineConfiguration(interfaceCount: Int, stopBits: Int): Boolean {
        val restrictedCp2105Port = driverName == "CP210x" && interfaceCount == 2 && portIndex == 1
        return !restrictedCp2105Port || stopBits != 2
    }
}

private fun tcpProtocolLabel(protocol: String): Int = when (protocol) {
    RadioControlSettings.TCP_PROTOCOL_HAMLIB -> R.string.rc_tcp_protocol_hamlib
    RadioControlSettings.TCP_PROTOCOL_KENWOOD_LAN -> R.string.rc_kenwood_lan
    else -> R.string.rc_tcp_protocol_raw
}

private fun validKenwoodLogin(model: String, login: RadioLanLogin): Boolean {
    val limit = if (model == RadioControlSettings.MODEL_KENWOOD_TS_990) 8 else 32
    return listOf(login.username, login.password).all { value ->
        value.length in 1..limit && value.all { it.code in 32..126 && it != ';' }
    }
}

@Composable
private fun KenwoodLanFields(model: String, login: RadioLanLogin, onChange: (RadioLanLogin) -> Unit) {
    OutlinedTextField(value = login.username, onValueChange = { onChange(login.copy(username = it)) },
        label = { Text(stringResource(R.string.rc_kenwood_username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = login.password, onValueChange = { onChange(login.copy(password = it)) },
        label = { Text(stringResource(R.string.rc_kenwood_password)) }, singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth())
    if (model == RadioControlSettings.MODEL_KENWOOD_TS_890) {
        FilterChip(selected = login.administrator, onClick = { onChange(login.copy(administrator = !login.administrator)) },
            label = { Text(stringResource(R.string.rc_kenwood_admin)) })
    }
}

internal data class RadioDeviceUiEntry(
    val name: String,
    val address: String,
    val usbDeviceId: Int? = null,
    val hasUsbPermission: Boolean = true,
    val isSupported: Boolean = true
)

private enum class UsbSelectionError(val messageResource: Int) {
    NOT_SELECTED(R.string.rc_usb_device_required),
    DEVICE_MISSING(R.string.rc_usb_device_missing),
    PERMISSION_REQUIRED(R.string.rc_usb_permission_required),
    INCOMPATIBLE(R.string.rc_usb_port_incompatible)
}

private data class UsbSerialUiSelector(
    val deviceId: Int,
    val controlInterfaceId: Int,
    val dataInterfaceId: Int,
    val vendorId: Int?,
    val productId: Int?,
    val driver: com.rtbishop.look4sat.core.domain.control.SerialUsbDriver? = null
)

private fun validateUsbSelection(
    manager: UsbManager,
    value: String,
    stopBits: Int
): UsbSelectionError? {
    val selector = parseUsbSerialUiSelector(value) ?: return UsbSelectionError.DEVICE_MISSING
    val device = resolveUsbSerialUiDevice(manager.deviceList.values, selector)
        ?: return UsbSelectionError.DEVICE_MISSING
    val port = device.usbSerialPorts(manager, selector.driver).firstOrNull {
        it.controlInterfaceId == selector.controlInterfaceId &&
            it.dataInterfaceId == selector.dataInterfaceId
    } ?: return UsbSelectionError.DEVICE_MISSING
    if (!port.supportsLineConfiguration(device.interfaceCount, stopBits)) {
        return UsbSelectionError.INCOMPATIBLE
    }
    return if (manager.hasPermission(device)) null else UsbSelectionError.PERMISSION_REQUIRED
}

private fun parseUsbSerialUiSelector(value: String): UsbSerialUiSelector? {
    val parts = value.split(':')
    if (parts.size !in setOf(3, 5, 6)) return null
    val deviceId = parts[0].toIntOrNull() ?: return null
    val controlId = parts[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val dataId = parts[2].toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val vendorId = parts.getOrNull(3)?.toIntOrNull()?.takeIf { it in 0..0xFFFF }
    val productId = parts.getOrNull(4)?.toIntOrNull()?.takeIf { it in 0..0xFFFF }
    if (parts.size >= 5 && (vendorId == null || productId == null)) return null
    val driver = if (parts.size == 6) com.rtbishop.look4sat.core.domain.control.SerialUsbDriver.entries
        .firstOrNull { it.name == parts[5] } ?: return null else null
    return UsbSerialUiSelector(deviceId, controlId, dataId, vendorId, productId, driver)
}

private fun resolveUsbSerialUiDevice(
    devices: Collection<UsbDevice>,
    selector: UsbSerialUiSelector
): UsbDevice? {
    val matchesIdentity: (UsbDevice) -> Boolean = { device ->
        selector.vendorId == null ||
            device.vendorId == selector.vendorId && device.productId == selector.productId
    }
    devices.firstOrNull { it.deviceId == selector.deviceId && matchesIdentity(it) }?.let { return it }
    if (selector.vendorId == null || selector.productId == null) return null
    return devices.filter(matchesIdentity).singleOrNull()
}

internal fun UsbDevice.usbSerialPorts(
    manager: UsbManager? = null,
    driver: com.rtbishop.look4sat.core.domain.control.SerialUsbDriver? = null
): List<UsbSerialUiPort> =
    com.rtbishop.look4sat.core.presentation.discoverAndroidSerialPorts(this, manager, driver).map {
        UsbSerialUiPort(it.driver.displayName, it.controlId, it.dataId, it.portIndex)
    }
