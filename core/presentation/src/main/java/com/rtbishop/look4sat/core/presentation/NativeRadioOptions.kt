package com.rtbishop.look4sat.core.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rtbishop.look4sat.core.domain.repository.NativeCwOptions
import com.rtbishop.look4sat.core.domain.repository.NativeCwSaveState
import kotlin.math.roundToInt

@Composable
fun NativeCwOptionsDialog(options: NativeCwOptions?, enabled: Boolean,
    onDismiss: () -> Unit, onApply: (NativeCwOptions) -> Unit,
    persistentSaveSupported: Boolean = false,
    saveState: NativeCwSaveState = NativeCwSaveState.IDLE,
    macroStatus: com.rtbishop.look4sat.core.domain.repository.HandsetMacroStatus? = null,
    onSync: (() -> Unit)? = null, onCancelSync: () -> Unit = {}, syncError: String? = null) {
    SharedDialog(title=stringResource(R.string.rc_cw_options),onDismissRequest=onDismiss,onCancel=onDismiss) { padding ->
        Column(Modifier.fillMaxWidth().heightIn(max=(LocalConfiguration.current.screenHeightDp*0.6f).dp)
            .verticalScroll(rememberScrollState()).padding(padding),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            NativeCwOptionsEditor(options,enabled,onApply,persistentSaveSupported,saveState,macroStatus,onSync,onCancelSync,syncError)
        }
    }
}

@Composable
fun NativeCwOptionsEditor(options: NativeCwOptions?, enabled: Boolean, onApply: (NativeCwOptions) -> Unit,
    persistentSaveSupported: Boolean, saveState: NativeCwSaveState,
    macroStatus: com.rtbishop.look4sat.core.domain.repository.HandsetMacroStatus? = null,
    onSync: (() -> Unit)? = null, onCancelSync: () -> Unit = {}, syncError: String? = null) {
    var draft by rememberSaveable(options,stateSaver=nativeCwDraftSaver) { mutableStateOf(options) }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(!persistentSaveSupported && options!=null) Text(stringResource(R.string.cw_save_upgrade))
            when(saveState) {
                NativeCwSaveState.SAVING -> Text(stringResource(R.string.cw_save_busy))
                NativeCwSaveState.SAVED -> if(draft?.copy(modified=false)==options?.copy(modified=false))
                    Text(stringResource(R.string.cw_save_done))
                NativeCwSaveState.FAILED -> Text(stringResource(R.string.cw_save_failed),color=MaterialTheme.colorScheme.error)
                else -> Unit
            }
            draft?.let { current -> CwOptionControls(current,enabled) {draft=it} }
                ?: Text(stringResource(R.string.cw_options_unavailable))
            Text(stringResource(R.string.rc_cw_save_on_radio))
            OutlinedButton(onClick={draft?.takeIf {enabled && persistentSaveSupported &&
                saveState!=NativeCwSaveState.SAVING && it.valid()}?.let(onApply)},
                enabled=enabled && persistentSaveSupported && saveState!=NativeCwSaveState.SAVING && draft?.valid()==true,
                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                Text(stringResource(R.string.cw_save_to_radio))
            }
            onSync?.let { sync ->
                OutlinedButton(onClick = sync, enabled = enabled && macroStatus?.busy != true,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.rc_cw_sync)) }
            }
            macroStatus?.let { status ->
                if (status.busy) {
                    Text(stringResource(if (status.waitingForConfirmation) R.string.rc_cw_sync_confirm else R.string.rc_cw_sync_busy))
                    OutlinedButton(onClick = onCancelSync) { Text(stringResource(android.R.string.cancel)) }
                } else if (status.phase == 8) Text(stringResource(R.string.rc_cw_sync_done))
            }
            syncError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

private val nativeCwDraftSaver=Saver<NativeCwOptions?,IntArray>(
    save={it?.let {p-> intArrayOf(p.wpm,p.pitch,p.volume,p.hang,p.keyer,p.spacing)} ?: intArrayOf()},
    restore={if(it.size==6) NativeCwOptions(it[0],it[1],it[2],it[3],it[4],it[5]) else null}
)

@Composable
private fun CwOptionControls(draft: NativeCwOptions, enabled: Boolean, onChange: (NativeCwOptions) -> Unit) {
    CwOptionSlider(stringResource(R.string.rc_l4s_wpm,draft.wpm),draft.wpm,10..45,enabled=enabled) {onChange(draft.copy(wpm=it))}
    CwOptionSlider(stringResource(R.string.rc_cw_pitch,draft.pitch*10),draft.pitch,45..120,5,enabled) {onChange(draft.copy(pitch=it))}
    CwOptionSlider(stringResource(R.string.rc_cw_volume,draft.volume),draft.volume,0..6,enabled=enabled) {onChange(draft.copy(volume=it))}
    CwOptionSlider(stringResource(R.string.rc_cw_hang,draft.hang*10),draft.hang,1..200,enabled=enabled) {onChange(draft.copy(hang=it))}
    val keyer=listOf("Iambic A","Iambic B","Ultimatic","Bug")[draft.keyer]
    CwOptionSlider(stringResource(R.string.rc_cw_keyer,keyer),draft.keyer,0..3,enabled=enabled) {onChange(draft.copy(keyer=it))}
    CwOptionSlider(stringResource(R.string.rc_cw_spacing,if(draft.spacing==0)stringResource(R.string.rc_cw_spacing_off) else "${draft.spacing} WPM"),
        if(draft.spacing==0)4 else draft.spacing,4..44,enabled=enabled) {onChange(draft.copy(spacing=if(it==4)0 else it))}
}

@Composable
private fun CwOptionSlider(label: String, value: Int, range: IntRange, step: Int=1, enabled: Boolean,
    onChange: (Int) -> Unit) {
    Text(label)
    Slider(value=value.toFloat(),valueRange=range.first.toFloat()..range.last.toFloat(),
        steps=((range.last-range.first)/step-1).coerceAtLeast(0),enabled=enabled,
        onValueChange={onChange((range.first+((it-range.first)/step).roundToInt()*step).coerceIn(range.first,range.last))})
}
