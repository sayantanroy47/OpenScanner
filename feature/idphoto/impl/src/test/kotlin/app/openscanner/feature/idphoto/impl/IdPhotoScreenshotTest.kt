// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import app.openscanner.core.presets.IdPhotoPresets
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The ID photo screen in every variant of the matrix (M1 1.20-02): the framing step with its guide and choices, and the
 * result with its notes and actions.
 *
 * The picture itself is not drawn - the screenshot has no file to decode - so the frame shows the preset's own colour under the
 * guide, which is what the guide is checked against. The screen has no approved artboard of its own; it follows the share
 * sheet and the review screen (chips, primary and secondary buttons, the screen header) and adds only the framing window.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IdPhotoScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val framing = IdPhotoUiState(
        loading = false,
        presetId = "uk_passport",
        sourceWidth = 3000,
        sourceHeight = 4000,
        zoom = 2f,
    )

    @Test
    fun frameStep() {
        screenshot.setContent {
            IdPhotoContent(framing, {}, {}, {}, {}, {})
        }
        screenshot.capture("id_photo_frame")
    }

    @Test
    fun resultStep() {
        val preset = IdPhotoPresets.byId("us_passport_visa")!!
        val state = framing.copy(
            presetId = preset.id,
            step = IdPhotoStep.RESULT,
            outcome = IdPhotoOutcome(
                photoPath = "missing.jpg",
                sheetPath = "missing-sheet.jpg",
                widthPx = preset.widthPx,
                heightPx = preset.heightPx,
                kilobytes = 188,
                fits = true,
                belowMinimum = false,
                copies = 6,
                backgroundReplaced = false,
                backgroundFailure = app.openscanner.core.domain.idphoto.BackgroundReplacer.Failure.NO_PLAIN_BACKGROUND,
            ),
        )
        screenshot.setContent {
            IdPhotoContent(state, {}, {}, {}, {}, {})
        }
        screenshot.capture("id_photo_result")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
