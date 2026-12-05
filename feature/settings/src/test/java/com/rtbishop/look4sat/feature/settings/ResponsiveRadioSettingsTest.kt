package com.rtbishop.look4sat.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.rtbishop.look4sat.core.domain.model.RadioControlSettings
import com.rtbishop.look4sat.core.presentation.AppDisplayDensity
import com.rtbishop.look4sat.core.presentation.MainTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w800dp-h360dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResponsiveRadioSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun landscapeScaledCatPagesKeepSaveAndCancelReachable() {
        val initial = RadioControlSettings(true, RadioControlSettings.MODEL_ICOM_IC705,
            "00:11:22:33:44:55", "", "IC-705", "", 19200, splitMode = true)
        val saved = mutableListOf<RadioControlSettings>()
        compose.setContent {
            AppDisplayDensity(1.3f) { MainTheme { RadioControlDialog(initial, {}, saved::add) } }
        }
        compose.onNodeWithText("Connection").assertIsDisplayed().performClick()
        compose.onNodeWithText("PTT", substring = false).assertIsDisplayed().performClick()
        compose.onNodeWithText("Radio", substring = false).assertIsDisplayed().performClick()
        compose.onNodeWithText("Radio Model").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Accept").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(initial.radioModel, saved.single().radioModel) }
    }
}
