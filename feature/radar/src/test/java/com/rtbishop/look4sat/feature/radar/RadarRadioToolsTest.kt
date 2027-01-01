package com.rtbishop.look4sat.feature.radar

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rtbishop.look4sat.core.presentation.MainTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w320dp-h640dp-port")
class RadarRadioToolsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun collapsedCardKeepsActiveTargetAndPendingSwitchCannotEditPreviousRadio() {
        assertEquals("iss", catTargetUuid(null, "iss"))
        assertEquals("iss", catTargetUuid("iss", "iss"))
        assertNull(catTargetUuid("next", "iss"))
        assertNull(catTargetUuid("next", null))
        assertNull(catTargetUuid(null, null))
    }

    @Test fun compactMenuRoutesBothRadioToolsIndependently() {
        val expanded = mutableStateOf(true)
        val calls = mutableListOf<String>()
        compose.setContent {
            MainTheme {
                RadarActionsMenu(
                    expanded = expanded.value,
                    onToggle = { expanded.value = !expanded.value },
                    onDismissRequest = { expanded.value = false },
                    hasPass = false, onAddToCalendar = {}, onMatch = {}, onMap = {},
                    recordingActive = false, onRecording = {},
                    onCat = { calls.add("cat") },
                    onSelfCheck = { calls.add("check") }
                )
            }
        }
        compose.onNodeWithText("CAT modes").assertIsDisplayed().performClick()
        compose.onNodeWithText("Radio check").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("cat", "check"), calls) }
    }
}
