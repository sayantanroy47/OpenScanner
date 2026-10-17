// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpiryState
import app.openscanner.core.model.KitItem
import app.openscanner.core.model.KitItemId
import app.openscanner.core.model.KitId
import app.openscanner.core.model.PersonDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The pure rules behind the shelves' screens: the expiry sentences, the cap presets, durations, the reminder and a kit's line answers. */
class ShelfRulesTest {
    private val now = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    private fun document(id: String, title: String = "Doc $id") = Document(
        id = DocumentId(id),
        title = title,
        createdAt = now,
        updatedAt = now,
    )

    private fun assigned(id: String, expiresAt: Instant?) = PersonDocument(document(id), expiresAt)

    @Test
    fun anExpiryWithNoDateHasNoSentence() {
        assertNull(expiryText(ExpiryState.NONE, null))
    }

    @Test
    fun anExpiryWithADateKeepsItsKindAndTheDay() {
        val line = expiryText(ExpiryState.SOON, now + 10.days)!!
        assertEquals(ExpiryLine.Kind.SOON, line.kind)
        assertTrue(line.day.isNotBlank())
        assertEquals(ExpiryLine.Kind.OK, expiryText(ExpiryState.OK, now + 400.days)!!.kind)
        assertEquals(ExpiryLine.Kind.EXPIRED, expiryText(ExpiryState.EXPIRED, now - 1.days)!!.kind)
    }

    @Test
    fun theDayIsFormattedAsTheLocaleWritesADate() {
        val day = formatDay(now)
        assertTrue(day.isNotBlank())
        assertTrue(day.any { it.isDigit() })
    }

    @Test
    fun aCapMovesThroughTheListAndWrapsToNoLimit() {
        val presets = KitCaps.presets
        assertEquals(presets[1], KitCaps.next(null))
        assertEquals(presets[2], KitCaps.next(presets[1]))
        assertEquals(presets[3], KitCaps.next(presets[2]))
        assertEquals(presets[4], KitCaps.next(presets[3]))
        assertNull(KitCaps.next(presets[4]))
    }

    @Test
    fun aCapThatIsNotAPresetMovesToNoLimit() {
        assertNull(KitCaps.next(12_345L))
    }

    @Test
    fun theNoLimitPresetIsFirstAndTheSizesAreAscending() {
        val presets = KitCaps.presets
        assertNull(presets.first())
        val sizes = presets.filterNotNull()
        assertEquals(sizes.sorted(), sizes)
        assertEquals(sizes.size, sizes.toSet().size)
    }

    @Test
    fun aDurationIsMinutesAndSecondsWithTwoDigitSeconds() {
        assertEquals("0:00", formatDuration(0L))
        assertEquals("1:05", formatDuration(65_000L))
        assertEquals("12:30", formatDuration(750_999L))
    }

    @Test
    fun aNegativeDurationReadsAsZero() {
        assertEquals("0:00", formatDuration(-5_000L))
    }

    @Test
    fun thePageReminderIsTheMostUrgentExpiry() {
        val page = PersonUiState(
            loaded = true,
            documents = listOf(
                assigned("ok", now + 400.days),
                assigned("soon", now + 5.days),
                assigned("none", null),
            ),
            now = now,
        )
        assertEquals(ExpiryState.SOON, page.reminder)
    }

    @Test
    fun anExpiredDocumentOutranksEverything() {
        val page = PersonUiState(
            documents = listOf(assigned("soon", now + 5.days), assigned("gone", now - 2.days)),
            now = now,
        )
        assertEquals(ExpiryState.EXPIRED, page.reminder)
    }

    @Test
    fun aPageWithNoExpiriesHasNoReminder() {
        assertEquals(ExpiryState.NONE, PersonUiState(documents = listOf(assigned("a", null)), now = now).reminder)
        assertEquals(ExpiryState.NONE, PersonUiState(now = now).reminder)
    }

    @Test
    fun aLineIsAnsweredByItsLiveDocumentAndNotByAnyOther() {
        val answered = KitItem(id = KitItemId("i1"), kitId = KitId("k"), label = "Photo", documentId = DocumentId("a"), position = 0)
        val unanswered = KitItem(id = KitItemId("i2"), kitId = KitId("k"), label = "Letter", documentId = null, position = 1)
        val state = KitUiState(documents = listOf(document("a")))
        assertEquals("a", state.documentFor(answered)?.id?.value)
        assertNull(state.documentFor(unanswered))
    }

    @Test
    fun aLineWhoseDocumentIsGoneReadsAsEmpty() {
        val orphan = KitItem(id = KitItemId("i3"), kitId = KitId("k"), label = "Old", documentId = DocumentId("trashed"), position = 2)
        assertNull(KitUiState(documents = listOf(document("a"))).documentFor(orphan))
    }

    @Test
    fun aFreshStateClaimsNothing() {
        val initial = KitUiState()
        assertFalse(initial.loaded)
        assertFalse(initial.failed)
        assertNull(initial.export)
    }
}
