// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The rules the shelves' models keep: the expiry bands, the card modes, the kinds' names and the storage sums (M2 6.6). */
class ShelvesModelTest {
    private val now = Instant.fromEpochMilliseconds(1_000_000_000_000L)

    @Test
    fun aMissingExpiryHasNoReminder() {
        assertEquals(ExpiryState.NONE, ExpiryState.of(null, now))
    }

    @Test
    fun aDateAlreadyPassedIsExpired() {
        assertEquals(ExpiryState.EXPIRED, ExpiryState.of(now - 1.days, now))
    }

    @Test
    fun aDateThatIsNowIsExpiredOnTheDay() {
        assertEquals(ExpiryState.EXPIRED, ExpiryState.of(now, now))
    }

    @Test
    fun aDateWithinSixtyDaysIsSoon() {
        assertEquals(ExpiryState.SOON, ExpiryState.of(now + 1.days, now))
        assertEquals(ExpiryState.SOON, ExpiryState.of(now + 60.days, now))
    }

    @Test
    fun aDateBeyondSixtyDaysIsOk() {
        assertEquals(ExpiryState.OK, ExpiryState.of(now + 61.days, now))
        assertEquals(ExpiryState.OK, ExpiryState.of(now + 3650.days, now))
    }

    @Test
    fun theSoonWindowIsSixtyDays() {
        assertEquals(60.days, ExpiryState.SOON_WINDOW)
    }

    @Test
    fun idCardsPassportsBusinessCardsAndCodesAreCards() {
        listOf(SourceMode.ID_CARD, SourceMode.PASSPORT, SourceMode.BUSINESS_CARD, SourceMode.BARCODE).forEach { mode ->
            assertTrue("$mode is a card", mode in CARD_SOURCE_MODES)
        }
    }

    @Test
    fun receiptsAndPlainDocumentsAreNotCards() {
        listOf(SourceMode.DOCUMENT, SourceMode.RECEIPT, SourceMode.BOOK, SourceMode.IMPORT).forEach { mode ->
            assertFalse("$mode is not a card", mode in CARD_SOURCE_MODES)
        }
    }

    @Test
    fun aPersonKindRoundTripsItsStoredName() {
        PersonKind.entries.forEach { kind ->
            assertEquals(kind, PersonKind.fromStored(kind.storedName))
        }
    }

    @Test
    fun anUnknownPersonKindReadsAsAPerson() {
        assertEquals(PersonKind.PERSON, PersonKind.fromStored("spaceship"))
    }

    @Test
    fun aHomeTileKindRoundTripsAndAnUnknownOneIsNull() {
        HomeTileKind.entries.forEach { kind ->
            assertEquals(kind, HomeTileKind.fromStored(kind.storedName))
        }
        assertNull(HomeTileKind.fromStored("smart_view"))
    }

    @Test
    fun everyKitTemplateHasItemsAndNoRepeatedItem() {
        KitTemplate.entries.forEach { template ->
            assertTrue("$template has items", template.itemKeys.isNotEmpty())
            assertEquals("$template keys are unique", template.itemKeys.size, template.itemKeys.toSet().size)
        }
    }

    @Test
    fun theStorageTotalIsTheSumOfEveryKind() {
        val breakdown = StorageBreakdown(
            originalBytes = 1,
            cacheBytes = 2,
            textBytes = 3,
            versionBytes = 4,
            audioBytes = 5,
            exportBytes = 6,
            otherBytes = 7,
        )
        assertEquals(28L, breakdown.totalBytes)
    }

    @Test
    fun addingBreakdownsAddsEveryField() {
        val a = StorageBreakdown(originalBytes = 10, cacheBytes = 1)
        val b = StorageBreakdown(originalBytes = 5, exportBytes = 2)
        val sum = a + b
        assertEquals(15L, sum.originalBytes)
        assertEquals(1L, sum.cacheBytes)
        assertEquals(2L, sum.exportBytes)
        assertEquals(18L, sum.totalBytes)
    }

    @Test
    fun anEmptyBreakdownTakesNothing() {
        assertEquals(0L, StorageBreakdown.Empty.totalBytes)
    }
}
