package com.rtbishop.look4sat.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rtbishop.look4sat.core.domain.repository.NativeCwSaveState
import com.rtbishop.look4sat.core.domain.repository.RadioTrackingState
import com.rtbishop.look4sat.core.presentation.NativeCwOptionsEditor
import com.rtbishop.look4sat.core.presentation.R

@Composable
internal fun HandsetSettingsContent(state: RadioTrackingState, step: String, onStepChange: (String) -> Unit,
    correctionStep: String, onCorrectionStepChange: (String) -> Unit, onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier) {
    val remote=state.remoteRadio
    val caps=remote?.capabilities
    val writable=remote?.connected==true && !state.frequencyEditingLocked
    Column(modifier,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if(remote?.connected!=true) Text(stringResource(R.string.rc_l4s_need_connection))
        else Text(remote.firmware,style=MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.handset_tracking_parameters),style=MaterialTheme.typography.titleSmall)
        val tuning=step.toLongOrNull()
        OutlinedTextField(value=step,onValueChange=onStepChange,
            label={Text(stringResource(R.string.rc_l4s_step))},
            isError=tuning==null || tuning !in 10L..10_000L || tuning%10!=0L,
            enabled=!state.referenceEditingLocked,singleLine=true,modifier=Modifier.fillMaxWidth())
        val correction=correctionStep.toLongOrNull()
        OutlinedTextField(value=correctionStep,onValueChange=onCorrectionStepChange,
            label={Text(stringResource(R.string.rc_l4s_correction_step))},
            isError=correction==null || correction !in 10L..1000L || correction%10!=0L,
            enabled=!state.referenceEditingLocked,singleLine=true,modifier=Modifier.fillMaxWidth())
        Text(stringResource(R.string.rc_cw_options),style=MaterialTheme.typography.titleSmall)
        NativeCwOptionsEditor(remote?.nativeCwOptions,writable,
            onApply={onAction(SettingsAction.SaveHandsetCwOptions(it))},
            persistentSaveSupported=caps?.persistentCwOptions==true,
            saveState=remote?.nativeCwSaveState ?: NativeCwSaveState.IDLE,
            macroStatus=remote?.handsetMacroStatus,
            onSync=if(caps?.handsetMacros==true) ({onAction(SettingsAction.SyncHandsetCwPresets)}) else null,
            onCancelSync={onAction(SettingsAction.CancelHandsetCwSync)})
        Text(stringResource(R.string.handset_ephemeris),style=MaterialTheme.typography.titleSmall)
        state.currentPass?.let {Text(it.name)} ?: Text(stringResource(R.string.handset_select_satellite))
        val uploadProgress=state.offlineSyncProgress
        if(uploadProgress!=null) {
            LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            Text(stringResource(R.string.rc_l4s_offline_progress,uploadProgress))
            OutlinedButton(onClick={onAction(SettingsAction.CancelHandsetEphemeris)},
                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                Text(stringResource(R.string.rc_l4s_offline_cancel))
            }
        } else {
            OutlinedButton(onClick={onAction(SettingsAction.SyncHandsetEphemeris)},
                enabled=writable && caps?.offlineEphemeris==true &&
                    state.currentPass?.catNum==state.selectedTransponder?.catnum && state.selectedTransponder!=null,
                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                Text(stringResource(R.string.rc_l4s_offline_sync))
            }
            if(remote?.offlineEphemerisStatus?.phase==5) Text(stringResource(R.string.rc_l4s_offline_ready))
        }
        state.lastCommandError?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        Spacer(Modifier.height(24.dp))
    }
}
