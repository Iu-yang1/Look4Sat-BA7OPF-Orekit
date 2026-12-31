// SPDX-License-Identifier: GPL-3.0-or-later
package com.rtbishop.look4sat.core.data.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.rtbishop.look4sat.core.domain.audio.MonitorOutput
import com.rtbishop.look4sat.core.domain.audio.RecordingState
import com.rtbishop.look4sat.core.domain.audio.TimestampedAudioChunk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull

/** Never use the system default output, which may be the transceiver's USB modulation input. */
private val mediaTypes = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
    AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER
)

private fun AudioDeviceInfo.asOutput() =
    MonitorOutput(id, type, productName.toString(), RadioAudioSession.deviceKey(this))

internal fun monitorOutputs(context: Context, txKey: String): List<MonitorOutput> =
    context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filter { it.type in mediaTypes }
        .map { it.asOutput() }
        .filterNot { it.key == txKey }
        .sortedByDescending { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

internal fun RecordingState.withMonitorOutputs(outputs: List<MonitorOutput>): RecordingState {
    if (outputs == monitorOutputs) return this
    val retained = monitorOutput?.takeIf { it in outputs }
    val lost = monitoring && retained == null
    return copy(monitorOutputs = outputs,
        monitorOutput = retained ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER },
        monitoring = monitoring && !lost, monitorFailed = monitorFailed || lost)
}

internal suspend fun monitorRecording(
    context: Context,
    target: MonitorOutput,
    chunks: Flow<TimestampedAudioChunk>,
    receiveOnly: () -> Boolean
) {
    val device = checkNotNull(context.getSystemService(AudioManager::class.java)
        .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { it.asOutput() == target })
    var track: AudioTrack? = null
    try {
        chunks.collect { chunk ->
            if (track?.sampleRate != chunk.sampleRate) {
                track?.release()
                track = null
                val rate = chunk.sampleRate
                val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT)
                check(minimum > 0)
                val output = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                    .setBufferSizeInBytes(maxOf(minimum, rate / 20 * 4))
                    .build()
                track = output
                check(output.setPreferredDevice(device))
                val silence = FloatArray(output.bufferSizeInFrames)
                check(output.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING) > 0)
                output.play()
                check(withTimeoutOrNull(2000) {
                    while (output.routedDevice?.id != target.id) delay(10)
                    true
                } == true)
                return@collect
            }
            val output = checkNotNull(track)
            var offset = 0
            while (offset < chunk.samples.size) {
                currentCoroutineContext().ensureActive()
                check(receiveOnly() && output.routedDevice?.id == target.id)
                val written = output.write(chunk.samples, offset, chunk.samples.size - offset,
                    AudioTrack.WRITE_NON_BLOCKING)
                check(written >= 0)
                if (written == 0) delay(4) else offset += written
            }
        }
    } finally {
        track?.release()
    }
}
