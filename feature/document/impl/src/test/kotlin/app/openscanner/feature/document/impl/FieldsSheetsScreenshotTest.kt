// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.domain.extract.ContactPhone
import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.extract.MrzParser
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.domain.extract.PhoneLabel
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
 * The business card and passport sheets (M1 1.14-02, 1.14-03). A bottom sheet opens in a window of its own, which a screenshot
 * of the screen does not see, so the sheets' contents are drawn on the sheet's own surface here.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FieldsSheetsScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    /** The values read from the text (M1 2.3-02), as the details sheet lists them: each with its page and how sure it is. */
    @Test
    fun extractedFieldsRead() {
        val fields = listOf(
            ExtractedField(
                field = MetadataField.DATE,
                value = "2026-03-14",
                confidence = 0.9f,
                pageId = "p1",
                pageIndex = 0,
                box = PageBox(0.1f, 0.2f, 0.4f, 0.25f),
                literal = "14/03/2026",
            ),
            ExtractedField(
                field = MetadataField.ISSUER,
                value = "Acme Ltd",
                confidence = 0.8f,
                pageId = "p2",
                pageIndex = 1,
                box = PageBox(0.1f, 0.02f, 0.3f, 0.06f),
                literal = "Acme Ltd",
            ),
            ExtractedField(
                field = MetadataField.TITLE,
                value = "Invoice INV-1042",
                confidence = 0.6f,
                pageId = "p1",
                pageIndex = 0,
                box = PageBox(0.1f, 0.12f, 0.5f, 0.16f),
                literal = "Invoice INV-1042",
            ),
        )
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.surfaceRaised)) {
                ExtractedRows(fields = fields, onOpenPage = {})
            }
        }
        screenshot.capture("fields_extracted")
    }

    @Test
    fun extractedFieldsNone() {
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.surfaceRaised)) {
                ExtractedRows(fields = emptyList(), onOpenPage = {})
            }
        }
        screenshot.capture("fields_extracted_none")
    }

    @Test
    fun contactRead() {
        val draft = ContactDraft(
            name = "Ada Lovelace",
            title = "Analyst",
            company = "Engine Works",
            phones = listOf(ContactPhone("+44 20 7946 0958", PhoneLabel.WORK)),
            emails = listOf("ada@example.org"),
        )
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.surfaceRaised)) {
                ContactSheetContent(draft = draft, reading = false, onAdd = {}, onShare = {}, onReadAgain = {})
            }
        }
        screenshot.capture("fields_contact")
    }

    @Test
    fun passportRead() {
        // The ICAO 9303 specimen.
        val mrz = MrzParser.parse(
            listOf("P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<", "L898902C36UTO7408122F1204159ZE184226B<<<<<10"),
        )
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.surfaceRaised)) {
                PassportSheetContent(mrz = mrz, reading = false, onReadAgain = {})
            }
        }
        screenshot.capture("fields_passport")
    }

    @Test
    fun passportNotRead() {
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.surfaceRaised)) {
                PassportSheetContent(mrz = null, reading = false, onReadAgain = {})
            }
        }
        screenshot.capture("fields_passport_none")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
