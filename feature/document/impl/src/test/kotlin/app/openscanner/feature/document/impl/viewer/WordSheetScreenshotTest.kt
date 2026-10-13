// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Point
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.engine.ocr.OcrWord
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Proofreading one word (M1 1.21-02): what was read, its other readings, and the ways to put it right. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WordSheetScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun wordWithReadings() {
        val box = listOf(Point(0.1f, 0.1f), Point(0.3f, 0.1f), Point(0.3f, 0.14f), Point(0.1f, 0.14f))
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.paper)) {
                WordSheet(
                    word = OcrWord("Invoíce", box, 0.62f),
                    candidates = listOf("Invoice", "lnvoice", "Invoiee"),
                    rereading = false,
                    onApply = {},
                    onReRead = {},
                    onClose = {},
                    canJoin = true,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        screenshot.capture("viewer_word_sheet")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
