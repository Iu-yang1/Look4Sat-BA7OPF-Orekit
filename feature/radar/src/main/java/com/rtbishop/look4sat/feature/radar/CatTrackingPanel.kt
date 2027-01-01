package com.rtbishop.look4sat.feature.radar

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.rtbishop.look4sat.core.presentation.SharedDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rtbishop.look4sat.core.domain.model.SatRadio
import com.rtbishop.look4sat.core.domain.utility.TrackingMode
import com.rtbishop.look4sat.core.presentation.R

// Collapsing a card clears the UI selection but keeps the CAT session.
// During a switch, never apply edits to the previous transponder.
internal fun catTargetUuid(expanded: String?, active: String?): String? =
    active?.takeIf { expanded == null || expanded == it }

@Composable
internal fun CatTrackingStatus(control: RadioControlSubState) {
    val status = when {
        control.catWarning != null -> control.catWarning
        control.errorMessage != null || !control.isReady -> null
        control.rxPanel.mode == null || control.catModes.contains("HOLD") -> stringResource(R.string.cat_hold)
        else -> null
    }
    if (status != null) Text(status, color = MaterialTheme.colorScheme.tertiary)
}

@Composable
internal fun CatTrackingDialog(
    radio: SatRadio?,
    control: RadioControlSubState,
    onAction: (RadarAction) -> Unit,
    dismiss: () -> Unit
) {
    SharedDialog(
        title = stringResource(R.string.cat_details),
        onDismissRequest = dismiss,
        onCancel = dismiss,
        cancelText = stringResource(R.string.maintenance_back)
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = padding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (radio == null || radio.uuid != control.selectedTransponderUuid) {
                Text(stringResource(R.string.cat_select_first))
            } else {
                key(radio.uuid) { CatTrackingPanel(radio, control, onAction) }
            }
        }
    }
}

@Composable
private fun CatTrackingPanel(radio: SatRadio, control: RadioControlSubState, onAction: (RadarAction) -> Unit) {
    val context = LocalContext.current
    val hold = stringResource(R.string.cat_hold)
    val auto = stringResource(R.string.cat_auto)
    val text = buildString {
        appendLine("${radio.catnum} · ${radio.info} · ${radio.uuid}")
        appendLine(control.catDevice)
        appendLine("RX  ${radio.downlinkMode ?: "?"} → ${control.rxPanel.mode ?: hold}")
        appendLine("TX  ${radio.uplinkMode ?: "?"} → ${if (radio.uplinkLow == null) "—" else control.txPanel.mode ?: hold}")
        appendLine(stringResource(R.string.cat_columns))
        fun row(leg: String, base: Long?, delta: Long?, target: Long?, actual: Long?) {
            appendLine("$leg  ${base ?: "—"} / ${delta ?: "—"} / ${target ?: "—"} / ${actual ?: "—"}")
        }
        row("RX", control.referenceRxHz, control.rxDopplerHz, control.targetRxHz, control.rxPanel.frequencyHz)
        if (radio.uplinkLow != null) row("TX", control.txBaseFrequencyHz, control.txDopplerHz, control.targetTxHz, control.txPanel.frequencyHz)
        appendLine("RX CAT=${control.rxPanel.isConnected} · TX CAT=${control.txPanel.isConnected} · PTT=${control.pttState}")
        append(control.catEvidence)
        control.catWarning?.let { appendLine(); append(it) }
        control.errorMessage?.let { appendLine(); append(it) }
    }
    Text(radio.info, style = MaterialTheme.typography.titleSmall)
    CatTrackingStatus(control)
    var rx by rememberSaveable(radio.uuid, control.catModes) { mutableStateOf(control.catModes.substringBefore('|')) }
    var tx by rememberSaveable(radio.uuid, control.catModes) { mutableStateOf(control.catModes.substringAfter('|', "")) }
    var persist by rememberSaveable(radio.uuid) { mutableStateOf(true) }
    CatChoice("RX", rx, auto, hold) { rx = it }
    if (radio.uplinkLow != null) CatChoice("TX", tx, auto, hold) { tx = it }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = persist, onCheckedChange = { persist = it })
        Text(stringResource(R.string.cat_remember))
    }
    FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = !control.frequencyEditingLocked, onClick = {
        val modes = if (rx.isEmpty() && tx.isEmpty()) "" else "$rx|$tx"
        onAction(RadarAction.OverrideCat(radio.uuid, modes, persist))
    }) { Text(stringResource(R.string.cat_apply)) }
    HorizontalDivider()
    Text(text, style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("CAT", text))
    }) { Text(stringResource(R.string.cat_copy)) }
}

@Composable
private fun CatChoice(leg: String, mode: String, auto: String, hold: String, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun name(value: String) = when (value) { "" -> auto; "HOLD" -> hold; else -> value }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$leg · ${name(mode)}  ▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (value in listOf("", "HOLD") + TrackingMode.entries.map { it.cat }) {
                DropdownMenuItem(text = { Text(name(value)) }, onClick = { select(value); open = false })
            }
        }
    }
}
