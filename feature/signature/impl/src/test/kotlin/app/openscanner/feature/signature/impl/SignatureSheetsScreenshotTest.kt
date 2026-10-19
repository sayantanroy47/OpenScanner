// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.viewer.ViewerOverlayContext
import app.openscanner.core.ui.viewer.ViewerPageSize
import app.openscanner.engine.signature.SignatureBitmap
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The signature layer's panels in both themes and every glass tier (M3 3.4): the library with and without entries, and the maker
 * with its pad. Baselines are recorded by the orchestrator's build pass; this phase writes the tests only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignatureSheetsScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val entries = listOf(
        SignatureAssetRecord(id = "s1", kind = "SIGNATURE", label = "", widthPx = 300, heightPx = 120, createdAt = 1_700_000_000_000L),
        SignatureAssetRecord(id = "s2", kind = "INITIALS", label = "", widthPx = 80, heightPx = 60, createdAt = 1_700_000_500_000L),
    )

    /** A picture of a signature-like stroke, the size the library shows as a thumbnail. */
    private fun thumbnail(): Bitmap {
        val width = 96
        val height = 48
        val pixels = IntArray(width * height)
        for (x in 6 until width - 6) {
            val y = (height / 2 + (kotlin.math.sin(x / 9.0) * 10).toInt())
            for (dy in -1..1) {
                val row = (y + dy).coerceIn(0, height - 1)
                pixels[row * width + x] = SignatureBitmap.argb(255, 27, 42, 74)
            }
        }
        return SignatureImaging.toBitmap(SignatureBitmap(width, height, pixels))
    }

    @Composable
    private fun Harness(content: @Composable BoxScope.(ViewerOverlayContext) -> Unit) {
        val glass = rememberGlassState()
        val context = ViewerOverlayContext(
            documentId = DocumentId("doc-screenshot"),
            pageCount = 3,
            currentPage = 0,
            pixelsPerPoint = 1f,
            glass = glass,
            origins = { Offset(16f, 16f) },
            sizes = { ViewerPageSize(612f, 792f) },
        )
        Box(Modifier.fillMaxSize().background(OsTheme.colors.background)) {
            content(context)
        }
    }

    @Test
    fun library_with_no_entries_yet() {
        screenshot.setContent {
            Harness { context ->
                SignatureLibrarySheet(
                    state = SignatureOverlayState(),
                    context = context,
                    onAction = {},
                    confirmThen = {},
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        screenshot.capture("signature_library_empty")
    }

    @Test
    fun library_with_two_entries() {
        val pictures = mapOf("s1" to thumbnail(), "s2" to thumbnail())
        screenshot.setContent {
            Harness { context ->
                SignatureLibrarySheet(
                    state = SignatureOverlayState(library = entries, pictures = pictures),
                    context = context,
                    onAction = {},
                    confirmThen = {},
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        screenshot.capture("signature_library_entries")
    }

    @Test
    fun maker_drawing_a_signature() {
        screenshot.setContent {
            Harness {
                SignatureMakerSheet(
                    state = SignatureOverlayState(sheet = SignatureSheet.CREATE),
                    onAction = {},
                    glass = rememberGlassState(),
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        screenshot.capture("signature_maker_draw")
    }

    @Test
    fun the_notice_after_a_picture_with_no_ink() {
        screenshot.setContent {
            Harness { context ->
                SignatureLayerPreview(context = context, notice = SignatureNotice.NO_INK)
            }
        }
        screenshot.capture("signature_notice_no_ink")
    }

    /** The bar with a notice, as the layer shows it after a picture with no ink. */
    @Composable
    private fun BoxScope.SignatureLayerPreview(context: ViewerOverlayContext, notice: SignatureNotice) {
        SignatureBar(
            state = SignatureOverlayState(notice = notice),
            context = context,
            pageCount = 3,
            onAction = {},
            glass = context.glass,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
