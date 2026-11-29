// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.openscanner.core.designsystem.component.OsTextField
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * The accessibility checks every screenshot runs ([ScreenAccessibility]) find faults on a Compose screen drawn on API 26, the
 * level the screenshots use. Without this test a check that reads no nodes, or no pixels, would pass every screen for ever.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenAccessibilityTest {
    @get:Rule
    val compose = createComposeRule()

    /** In report mode nothing fails, which is what these tests look for; they run when the checks enforce. */
    @Before
    fun enforcing() {
        assumeTrue(System.getenv("OPENSCANNER_A11Y") != "report")
    }

    private fun check(): Throwable? = runCatching { ScreenAccessibility.check("test", compose) }.exceptionOrNull()

    /** What ATF concluded about each node, so a failure here says why. */
    private fun explain(): String = ScreenAccessibility.results(compose)
        .filter { it.type != AccessibilityCheckResultType.NOT_RUN || it.element?.isImportantForAccessibility == true }
        .joinToString("\n") {
            "${it.sourceCheckClass.simpleName} ${it.type} ${it.element?.className} ${it.element?.boundsInScreen}: " +
                it.getMessage(Locale.ENGLISH)
        }

    @Test
    fun faintTextFails() {
        compose.setContent {
            Column(Modifier.background(Color.White).padding(24.dp)) {
                BasicText("Faint words", style = TextStyle(color = Color(0xFFDDDDDD), fontSize = 16.sp))
            }
        }
        val failure = check()
        assertWithMessage(explain()).that(failure).isInstanceOf(AssertionError::class.java)
        assertThat(failure!!.message).contains(ScreenAccessibility.MEASURED_CONTRAST)
    }

    /**
     * A clickable smaller than 48 dp is not a fault on its own: Compose widens its touch area to the 48 dp minimum, and reports
     * that area to accessibility, so a finger and TalkBack both reach it.
     */
    @Test
    fun aSmallClickableIsWidenedByCompose() {
        compose.setContent {
            Column(Modifier.background(Color.White).padding(24.dp)) {
                Box(Modifier.size(16.dp).background(Color.Black).semantics { contentDescription = "Tiny" }.clickable {})
            }
        }
        assertWithMessage(explain()).that(check()).isNull()
    }

    /** A dialog is a window of its own, over the activity's: its content is checked too. */
    @Test
    fun faintTextInADialogFails() {
        compose.setContent {
            Box(Modifier.background(Color.White).padding(24.dp)) {
                BasicText("Clear words", style = TextStyle(color = Color(0xFF111111), fontSize = 16.sp))
            }
            Dialog(onDismissRequest = {}) {
                Box(Modifier.background(Color.White).padding(24.dp)) {
                    BasicText("Faint words", style = TextStyle(color = Color(0xFFDDDDDD), fontSize = 16.sp))
                }
            }
        }
        val failure = check()
        assertWithMessage(explain()).that(failure).isInstanceOf(AssertionError::class.java)
        assertThat(failure!!.message).contains("Faint words")
    }

    /** The app's own labelled field: its label is its name, so TalkBack reads it, and the check must not call it unlabelled. */
    @Test
    fun theAppsTextFieldHasAName() {
        compose.setContent {
            OsScreenshotContent(ThemeVariant.of()) {
                OsTextField(value = "", onValueChange = {}, label = "Password", modifier = Modifier.padding(24.dp))
            }
        }
        val tree = compose.onRoot(useUnmergedTree = true).printToString()
        assertWithMessage(explain() + "\n" + tree).that(check()).isNull()
    }

    @Test
    fun aLabelledTargetAndDarkTextPass() {
        compose.setContent {
            Column(Modifier.background(Color.White).padding(24.dp)) {
                Box(Modifier.size(48.dp).background(Color.Black).semantics { contentDescription = "Big" }.clickable {})
                BasicText("Clear words", style = TextStyle(color = Color(0xFF111111), fontSize = 16.sp))
            }
        }
        assertThat(check()).isNull()
    }

    @Test
    fun aTargetWithoutALabelFails() {
        compose.setContent {
            Box(Modifier.background(Color.White).padding(24.dp)) {
                Box(Modifier.size(48.dp).background(Color.Black).clickable {})
            }
        }
        val failure = assertThrows(AssertionError::class.java) { check()?.let { throw it } }
        assertThat(failure.message).contains("SpeakableTextPresentCheck")
    }
}
