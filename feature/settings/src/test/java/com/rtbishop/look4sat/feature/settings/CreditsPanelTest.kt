package com.rtbishop.look4sat.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.rtbishop.look4sat.core.presentation.MainTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h800dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CreditsPanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun narrowLayoutShowsContributorsAndKeepsLicenseReachable() {
        compose.setContent {
            MainTheme {
                Column(Modifier.width(260.dp).verticalScroll(rememberScrollState())) { CreditsPanel() }
            }
        }
        for (call in listOf("BG5JSU (Iu-yang1)", "BA7OPF", "BH2VSQ", "BG7NTA", "BA7NDZ")) {
            compose.onNodeWithText(call).assertExists()
        }
        compose.onNodeWithText("GNU GPL v3.0").assertDoesNotExist()
        compose.onNodeWithText("Full credits").assertDoesNotExist()
        compose.onNodeWithText("Open source and technical support").performScrollTo().performClick()
        compose.onNodeWithText("Arty Bishop (rt-bishop)").performScrollTo()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("License and disclaimer").performScrollTo().performClick()
        compose.onNodeWithText("GNU GPL v3.0").performScrollTo()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("GNU GPL v3.0").assertDoesNotExist()
    }
}
