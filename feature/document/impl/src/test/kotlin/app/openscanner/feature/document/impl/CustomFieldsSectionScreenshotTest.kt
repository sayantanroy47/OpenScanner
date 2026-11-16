// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.domain.fields.CustomFieldDef
import app.openscanner.core.domain.fields.CustomFieldValue
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.fields.ValueSource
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
 * The Fields section of the details sheet in the matrix (M6 6.1-05): one field of each kind, with some of them set, and a document type
 * that defines none, which draws nothing. Each field is drawn in its resting state; the editor opens on a tap and is not captured here.
 * Baselines are recorded by the build pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomFieldsSectionScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SettingsScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val definitions = listOf(
        CustomFieldDef(id = "f-text", docType = "receipt", name = "Policy no", kind = FieldKind.TEXT, choices = emptyList(), sortOrder = 0),
        CustomFieldDef(
            id = "f-number",
            docType = "receipt",
            name = "Quantity",
            kind = FieldKind.NUMBER,
            choices = emptyList(),
            sortOrder = 1,
        ),
        CustomFieldDef(
            id = "f-date",
            docType = "receipt",
            name = "Expiry date",
            kind = FieldKind.DATE,
            choices = emptyList(),
            sortOrder = 2,
        ),
        CustomFieldDef(id = "f-money", docType = "receipt", name = "Amount", kind = FieldKind.MONEY, choices = emptyList(), sortOrder = 3),
        CustomFieldDef(
            id = "f-choice",
            docType = "receipt",
            name = "Paid",
            kind = FieldKind.CHOICE,
            choices = listOf("Yes", "No"),
            sortOrder = 4,
        ),
    )

    private val values = mapOf(
        "f-text" to CustomFieldValue(fieldId = "f-text", value = "4411-22", source = ValueSource.AUTO),
        "f-date" to CustomFieldValue(fieldId = "f-date", value = "2026-03-14", source = ValueSource.PERSON),
        "f-money" to CustomFieldValue(fieldId = "f-money", value = "12.50 EUR", source = ValueSource.PERSON),
        "f-choice" to CustomFieldValue(fieldId = "f-choice", value = "No", source = ValueSource.PERSON),
    )

    private fun section(fields: List<CustomFieldDef>, current: Map<String, CustomFieldValue>) {
        screenshot.setContent {
            CustomFieldsSection(
                fields = fields,
                values = current,
                onSave = { _, _ -> },
                onClear = {},
            )
        }
    }

    @Test
    fun fieldsOfEveryKindSomeSet() {
        section(definitions, values)
        screenshot.capture("custom_fields_mixed")
    }

    @Test
    fun fieldsAllUnset() {
        section(definitions, emptyMap())
        screenshot.capture("custom_fields_unset")
    }

    @Test
    fun documentTypeWithNoFieldsDrawsNothing() {
        section(emptyList(), emptyMap())
        screenshot.capture("custom_fields_none")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
