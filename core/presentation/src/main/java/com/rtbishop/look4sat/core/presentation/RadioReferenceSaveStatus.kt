package com.rtbishop.look4sat.core.presentation

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.rtbishop.look4sat.core.domain.repository.ReferenceSaveState

@Composable
fun RadioReferenceSaveStatus(state: ReferenceSaveState) {
    val message=when(state) {
        ReferenceSaveState.PHONE -> R.string.reference_saved_phone
        ReferenceSaveState.SAVING -> R.string.reference_saving_radio
        ReferenceSaveState.RADIO -> R.string.reference_saved_radio
        ReferenceSaveState.FAILED -> R.string.reference_radio_failed
        ReferenceSaveState.REQUIRES_FIRMWARE -> R.string.reference_radio_upgrade
        ReferenceSaveState.IDLE -> null
    }
    message?.let {Text(stringResource(it),style=MaterialTheme.typography.bodySmall)}
}
