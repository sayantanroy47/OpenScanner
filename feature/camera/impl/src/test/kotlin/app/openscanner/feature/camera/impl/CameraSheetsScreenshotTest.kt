// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.feature.camera.contract.LiveTextLine
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The camera's sheets and overlays that open over the viewfinder, which the camera screen's own baselines cannot reach: the
 * lines Text grab read (M1 1.15-01), the live text outlines, and the book's start page (M1 1.7-04). They are drawn over a
 * plain dark picture, as the viewfinder would be.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraSheetsScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private fun overViewfinder(content: @Composable BoxScope.() -> Unit) {
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(VIEWFINDER), content = content)
        }
    }

    @Test
    fun textGrabLines() {
        overViewfinder {
            TextGrabSheet(
                state = TextGrabState.Lines(listOf("Platform 9", "Departures 14:05", "Keep your ticket")),
                glass = rememberGlassState(),
                onDismiss = {},
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        screenshot.capture("camera_textgrab_lines")
    }

    @Test
    fun liveTextOutlines() {
        overViewfinder {
            LiveTextOverlay(
                lines = listOf(
                    LiveTextLine("Platform 9", 0.12f, 0.30f, 0.62f, 0.35f),
                    LiveTextLine("Departures 14:05", 0.12f, 0.38f, 0.80f, 0.42f),
                ),
                onPick = {},
            )
        }
        screenshot.capture("camera_live_text")
    }

    @Test
    fun barcodeResult() {
        val code = app.openscanner.engine.barcode.BarcodeValue(
            text = "https://openscanner.app/help",
            bytes = ByteArray(0),
            symbology = app.openscanner.engine.barcode.Symbology.QR_CODE,
            corners = FloatArray(0),
        )
        overViewfinder {
            app.openscanner.feature.camera.impl.barcode.BarcodeResultSheet(
                value = code,
                glass = rememberGlassState(),
                onDismiss = {},
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        screenshot.capture("camera_barcode_result")
    }

    @Test
    fun bookStartPage() {
        overViewfinder {
            BookStartSheet(startPage = 34, onSet = {}, onCancel = {}, modifier = Modifier.align(Alignment.BottomCenter))
        }
        screenshot.capture("camera_book_start")
    }

    companion object {
        private val VIEWFINDER = Color(0xFF3A3530)

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
