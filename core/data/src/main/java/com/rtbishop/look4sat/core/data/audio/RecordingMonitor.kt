// SPDX-License-Identifier: GPL-3.0-or-later
package com.rtbishop.look4sat.core.data.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.rtbishop.look4sat.core.domain.audio.TimestampedAudioChunk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull

/** Never use the system default output, which may be the transceiver's USB modulation input. */
internal suspend fun monitorOnPhone(
    context: Context,
    chunks: Flow<TimestampedAudioChunk>,
    receiveOnly: () -> Boolean
) {
    val speaker = checkNotNull(context.getSystemService(AudioManager::class.java)
        .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER })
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
                check(output.setPreferredDevice(speaker))
                val silence = FloatArray(output.bufferSizeInFrames)
                check(output.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING) > 0)
                output.play()
                check(withTimeoutOrNull(750) {
                    while (output.routedDevice?.id != speaker.id) delay(10)
                    true
                } == true)
                return@collect
            }
            val output = checkNotNull(track)
            var offset = 0
            while (offset < chunk.samples.size) {
                currentCoroutineContext().ensureActive()
                check(receiveOnly() && output.routedDevice?.id == speaker.id)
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
