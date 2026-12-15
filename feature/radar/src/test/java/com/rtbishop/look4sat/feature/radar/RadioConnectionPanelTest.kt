package com.rtbishop.look4sat.feature.radar

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rtbishop.look4sat.core.domain.model.MissingRadio
import com.rtbishop.look4sat.core.domain.repository.RadioNotice
import com.rtbishop.look4sat.core.domain.repository.RadioTuning
import com.rtbishop.look4sat.core.domain.repository.TuningEvidence
import com.rtbishop.look4sat.core.presentation.formatFrequency
import com.rtbishop.look4sat.core.presentation.radioFrequencyDisplay
import com.rtbishop.look4sat.core.presentation.MainTheme
import com.rtbishop.look4sat.core.presentation.RadioNoticeText
import com.rtbishop.look4sat.core.presentation.RadioRetryRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-port")
class RadioConnectionPanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun nominalAndAcknowledgedTargetsNeverReplaceMissingReadbacks() {
        val nominal = 145_900_000L
        val target = nominal + 540L
        val pending = RadioTuning(target, null, TuningEvidence.ACK_ONLY)
        assertEquals(formatFrequency(nominal), radioFrequencyDisplay(null, null, nominal))
        assertEquals("→ ${formatFrequency(target)}", radioFrequencyDisplay(null, pending, nominal))
        assertEquals(null, radioFrequencyDisplay(null, pending.copy(evidence = TuningEvidence.UNKNOWN), nominal))
        assertEquals(formatFrequency(target - 10L), radioFrequencyDisplay(target - 10L, pending, nominal))
    }

    @Test fun missingPeerCanOnlyRetryWhileIdleAndKeepsTheHealthyRoleVisible() {
        val enabled = mutableStateOf(false)
        var retries = 0
        compose.setContent {
            MainTheme {
                Column {
                    RadioNoticeText(if (enabled.value) null else RadioNotice.STOP_TO_RETRY)
                    RadioRetryRow(MissingRadio.RX, enabled.value) { retries++ }
                }
            }
        }
        compose.onNodeWithText("Stop tracking to retry the missing radio.").assertExists()
        compose.onNodeWithText("TX", substring = true).assertExists()
        compose.onNodeWithText("Retry RX", substring = true).assertIsNotEnabled()
        compose.runOnIdle { enabled.value = true }
        compose.onNodeWithText("Retry RX", substring = true).assertIsEnabled().performClick()
        assertEquals(1, retries)
    }

    @Test fun unknownTransmitAndWindowWaitAreDistinctActionableStates() {
        val notice = mutableStateOf(RadioNotice.WAIT_WINDOW)
        compose.setContent { MainTheme { RadioNoticeText(notice.value) } }
        compose.onNodeWithText("Waiting for the FT4 tuning window").assertExists()
        compose.runOnIdle { notice.value = RadioNotice.TX_UNKNOWN }
        compose.onNodeWithText("Waiting for the FT4 tuning window").assertDoesNotExist()
        compose.onNodeWithText("TX status unknown. Check the radio before retrying.").assertExists()
    }
}
