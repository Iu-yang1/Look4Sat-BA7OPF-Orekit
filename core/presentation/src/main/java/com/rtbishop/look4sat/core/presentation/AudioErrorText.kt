package com.rtbishop.look4sat.core.presentation

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.rtbishop.look4sat.core.domain.audio.AudioFailureCode
import com.rtbishop.look4sat.core.domain.audio.audioFailureCode

internal fun audioErrorResource(code: AudioFailureCode): Int = when (code) {
    AudioFailureCode.INPUT_UNAVAILABLE -> R.string.audio_error_input_unavailable
    AudioFailureCode.INPUT_ROUTE_CHANGED -> R.string.audio_error_input_route
    AudioFailureCode.INPUT_READ_FAILED -> R.string.audio_error_input_read
    AudioFailureCode.INPUT_FORMAT_UNSUPPORTED -> R.string.audio_error_input_format
    AudioFailureCode.OUTPUT_UNAVAILABLE -> R.string.audio_error_output_unavailable
    AudioFailureCode.OUTPUT_ROUTE_CHANGED -> R.string.audio_error_output_route
    AudioFailureCode.CONNECTION_REQUIRED -> R.string.audio_error_connection
    AudioFailureCode.TIMING_INVALID -> R.string.audio_error_timing
    AudioFailureCode.SELF_CHECK_REQUIRED -> R.string.audio_error_selfcheck
    AudioFailureCode.LINK_FAILED -> R.string.audio_error_link
}

@Composable
fun audioErrorText(message: String, fallback: AudioFailureCode? = null): String =
    (audioFailureCode(message) ?: fallback)?.let { stringResource(audioErrorResource(it)) } ?: message
