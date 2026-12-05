package com.rtbishop.look4sat.core.domain.audio

import org.junit.Assert.*
import org.junit.Test

class AudioFailureTest {
    @Test fun diagnosticDetailsSurviveStringBoundaryWithoutChangingErrorIdentity() {
        val error = AudioFailure(AudioFailureCode.INPUT_READ_FAILED, "AudioRecord.read=-3")
        val message = audioFailureMessage(error, AudioFailureCode.LINK_FAILED)
        assertEquals(AudioFailureCode.INPUT_READ_FAILED, audioFailureCode(message))
        assertTrue(message.contains("AudioRecord.read=-3"))
        assertEquals(AudioFailureCode.INPUT_READ_FAILED, audioFailureCode("Capture failed: $message"))
    }

    @Test fun unknownAndMalformedCodesDoNotBecomeTrustedErrors() {
        assertNull(audioFailureCode("普通错误"))
        assertNull(audioFailureCode("[audio:UNKNOWN]"))
        assertNull(audioFailureCode("[audio:INPUT_READ_FAILED"))
        assertEquals(AudioFailureCode.LINK_FAILED,
            audioFailureCode(audioFailureMessage(IllegalStateException("socket closed"), AudioFailureCode.LINK_FAILED)))
    }

    @Test fun disconnectedOutputStillCannotFallBackToSpeaker() {
        val failure = runCatching { RadioAudioPolicy.requireRoute("usb:tx", "speaker") }.exceptionOrNull()
        assertTrue(failure is AudioFailure)
        assertEquals(AudioFailureCode.OUTPUT_ROUTE_CHANGED, audioFailureCode(failure?.message.orEmpty()))
    }
}
