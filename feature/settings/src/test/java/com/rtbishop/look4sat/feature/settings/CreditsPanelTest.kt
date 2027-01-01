package com.rtbishop.look4sat.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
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

    @Test fun workListBelongsToForkMaintainerAndCreditsStayInTheirSections() {
        compose.setContent {
            MainTheme {
                Column(Modifier.width(260.dp).verticalScroll(rememberScrollState())) { FullCredits() }
            }
        }
        fun belongs(text: String, section: String) {
            compose.onNodeWithText(text, useUnmergedTree = true)
                .assert(hasAnyAncestor(hasTestTag("credits.$section")))
        }
        belongs("BG5JSU (Iu-yang1)", "maintainer")
        belongs("Migration to Orekit and astronomical calculations", "maintainer")
        belongs("Architecture improvements, upstream integration and maintenance", "maintainer")
        belongs("Arty Bishop (rt-bishop)", "upstream")
        belongs("BA7OPF", "upstream")
        for (call in listOf("BH2VSQ", "BG7NTA", "BA7NDZ")) belongs(call, "collaborators")
    }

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
        for (title in listOf("Full credits", "Open source and technical support")) {
            compose.onNodeWithText(title).performScrollTo().performClick()
            compose.onNodeWithText("Back").performClick()
        }
        compose.onNodeWithText("License and disclaimer").performScrollTo().performClick()
        compose.onNodeWithText("GNU GPL v3.0").performScrollTo()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("GNU GPL v3.0").assertDoesNotExist()
    }
}
