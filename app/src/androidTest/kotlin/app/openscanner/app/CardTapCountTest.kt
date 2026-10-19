// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.datastore.onboarding.OnboardingSettings
import app.openscanner.core.model.HomeTile
import app.openscanner.core.model.HomeTileKind
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import app.openscanner.feature.library.impl.R as LibraryR
import app.openscanner.feature.shelves.impl.R as ShelvesR

/**
 * A card opens in two taps from Home (M2 6.6, FR-LIB-016, the exit criterion of phase 6.6).
 *
 * The seeded card is a business card with a barcode, pinned to Home as the IDs and cards tile. The first tap is the tile, which opens the
 * shelf; the second is the card, which opens its screen with the code drawn for a scanner. The test performs exactly those two taps and
 * then checks that the code is on screen, so a third step would fail it. It runs on the emulator, as the other tap-count test does.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CardTapCountTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val container get() = (context as OpenScannerApplication).container

    @Before
    fun aReturningPersonWithACardOnHome() {
        val onboarding = container.settingsStoreFactory.create(
            name = OnboardingSettings.STORE,
            serializer = OnboardingSettings.serializer(),
            default = OnboardingSettings.Default,
        )
        runBlocking {
            onboarding.update { OnboardingSettings(done = true) }
            container.database.documentDao().insert(
                DocumentEntity(
                    id = CARD_ID,
                    kind = "SCAN",
                    title = CARD_TITLE,
                    docType = "businesscard",
                    typeConfidence = null,
                    pageCount = 1,
                    sizeBytes = 10,
                    pinned = false,
                    color = null,
                    sourceMode = "businesscard",
                    processingState = "IDLE",
                    createdAt = 1,
                    updatedAt = 1,
                    trashedAt = null,
                    isDraft = false,
                    barcode = CARD_CODE,
                ),
            )
            container.homeTileRepository.pin(HomeTileKind.SHELF, HomeTile.SHELF_TARGET)
        }
    }

    @Test
    fun theShelfTileThenTheCardShowsTheCodeInTwoTaps() {
        val shelfTile = context.getString(LibraryR.string.os_feature_library_impl_home_cards)
        val codeDescription = context.getString(ShelvesR.string.os_feature_shelves_impl_card_code_description, CARD_CODE)

        ActivityScenario.launch(MainActivity::class.java).use {
            // Tap 1: the Home tile opens the shelf.
            compose.waitUntilAtLeastOneExists(hasText(shelfTile), TIMEOUT)
            compose.onNodeWithText(shelfTile).performClick()

            // Tap 2: the card's row opens the card.
            compose.waitUntilAtLeastOneExists(hasText(CARD_TITLE), TIMEOUT)
            compose.onNodeWithText(CARD_TITLE).performClick()

            // The code is drawn for a scanner, and nothing else was needed.
            compose.waitUntilAtLeastOneExists(hasContentDescription(codeDescription), TIMEOUT)
        }
    }

    private companion object {
        const val CARD_ID = "tap-count-card"
        const val CARD_TITLE = "Tap count membership"
        const val CARD_CODE = "4006381333931"
        const val TIMEOUT = 15_000L
    }
}
