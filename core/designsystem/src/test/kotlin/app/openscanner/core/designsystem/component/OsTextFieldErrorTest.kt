// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A field that does not accept its value says why under it, and TalkBack reads that reason as the field's error (A13b-043).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OsTextFieldErrorTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun an_error_field_carries_its_reason_as_its_error() {
        rule.setContent {
            OpenScannerTheme(glassTier = GlassTier.FROSTED) {
                OsTextField(
                    value = "not an address",
                    onValueChange = {},
                    label = "Email",
                    isError = true,
                    supportingText = "Enter an address like name@example.com",
                )
            }
        }

        rule.onNode(hasContentDescription("Email"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter an address like name@example.com"))
    }

    @Test
    fun a_field_without_an_error_has_no_error_message() {
        rule.setContent {
            OpenScannerTheme(glassTier = GlassTier.FROSTED) {
                OsTextField(value = "", onValueChange = {}, label = "Email", supportingText = "Optional")
            }
        }

        rule.onNode(hasContentDescription("Email"))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error).not())
    }
}
