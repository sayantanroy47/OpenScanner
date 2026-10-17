// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.engine.barcode.BarcodeEncoder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.Instant

/**
 * The IDs and cards shelf and one card, drawn from their state in every variant of the matrix (M1 plan 1.1-11): both themes, the glass
 * tiers, right-to-left and 200 % text.
 *
 * Baselines are not recorded in this pass (it has no Gradle run); the orchestrator records them on the merged branch.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShelvesScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `LockScreenScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val stamp = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    private fun card(id: String, title: String, mode: SourceMode, sensitive: Boolean = false, code: String? = null) = Document(
        id = DocumentId(id),
        title = title,
        sourceMode = mode,
        createdAt = stamp,
        updatedAt = stamp,
        sensitive = sensitive,
        barcode = code,
    )

    @Test
    fun shelfWithCardsPinnedToHome() {
        val cards = listOf(
            card("c1", "Library membership", SourceMode.BARCODE, code = "4006381333931"),
            card("c2", "Passport", SourceMode.PASSPORT, sensitive = true),
            card("c3", "Ana Rao, Designer", SourceMode.BUSINESS_CARD),
        )
        screenshot.setContent {
            ShelfContent(
                state = ShelfUiState(cards = cards, pinned = true, loaded = true),
                onBack = {},
                onTogglePinned = {},
                onOpenCard = {},
                onOpenPeople = {},
                onOpenKits = {},
            )
        }
        screenshot.capture("shelf_with_cards")
    }

    @Test
    fun shelfWhenEmpty() {
        screenshot.setContent {
            ShelfContent(
                state = ShelfUiState(loaded = true),
                onBack = {},
                onTogglePinned = {},
                onOpenCard = {},
                onOpenPeople = {},
                onOpenKits = {},
            )
        }
        screenshot.capture("shelf_empty")
    }

    @Test
    fun cardWithItsCodeDrawnForAScanner() {
        val text = "4006381333931"
        val document = card("c1", "Library membership", SourceMode.BARCODE, code = text)
        screenshot.setContent {
            CardContent(
                state = CardUiState(
                    loaded = true,
                    document = document,
                    lockSet = true,
                    code = BarcodeEncoder.encodeAuto(text),
                    codeText = text,
                ),
                onBack = {},
                onUnlock = {},
                onToggleSensitive = {},
                onOpenDocument = {},
            )
        }
        screenshot.capture("card_with_code")
    }

    @Test
    fun sensitiveCardWaitsForTheLock() {
        val document = card("c2", "Passport", SourceMode.PASSPORT, sensitive = true)
        screenshot.setContent {
            CardContent(
                state = CardUiState(loaded = true, document = document, lockSet = true),
                onBack = {},
                onUnlock = {},
                onToggleSensitive = {},
                onOpenDocument = {},
            )
        }
        screenshot.capture("card_sensitive_locked")
    }

    @Test
    fun sensitiveCardWithoutAnAppLockSaysSo() {
        val document = card("c2", "Passport", SourceMode.PASSPORT, sensitive = true)
        screenshot.setContent {
            CardContent(
                state = CardUiState(loaded = true, document = document, lockSet = false),
                onBack = {},
                onUnlock = {},
                onToggleSensitive = {},
                onOpenDocument = {},
            )
        }
        screenshot.capture("card_sensitive_needs_lock")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
