package com.rtbishop.look4sat.core.domain.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceEditingStateTest {
    @Test fun disconnectedUnknownRadioDoesNotBlockPhoneOnlyReferenceEdits() {
        val state=RadioTrackingState(pttState=PttState.ERROR,catTransmitStateKnown=false,
            remoteRadio=RemoteRadioState(connected=false,transmitStateKnown=false,txSource=2))
        assertTrue(state.frequencyEditingLocked)
        assertFalse(state.referenceEditingLocked)
    }

    @Test fun localTransmitAndConnectedUnknownRadioStillBlockReferenceEdits() {
        assertTrue(RadioTrackingState(transmitOwner=RadioTransmitOwner.CW).referenceEditingLocked)
        assertTrue(RadioTrackingState(txLeaseId=1L).referenceEditingLocked)
        assertTrue(RadioTrackingState(trackingPhase=TrackingPhase.INITIALIZING).referenceEditingLocked)
        assertTrue(RadioTrackingState(txConnected=true,catTransmitStateKnown=false).referenceEditingLocked)
        assertTrue(RadioTrackingState(txConnected=true,
            remoteRadio=RemoteRadioState(connected=true,nativeProfileSaving=true)).referenceEditingLocked)
    }
}
