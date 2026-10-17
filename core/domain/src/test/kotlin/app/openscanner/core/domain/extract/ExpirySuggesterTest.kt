// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/** The expiry a document's text suggests, and the rule that keeps an issue date from being offered as a deadline (M2 6.6, FR-LIB-015). */
class ExpirySuggesterTest {
    private val today: LocalDate = LocalDate.of(2026, 10, 17)
    private val en = Locale.forLanguageTag("en-GB")

    @Test
    fun aDateOnAnExpiryLineIsSuggested() {
        val suggestion = ExpirySuggester.suggest(listOf("Expiry date 17 Oct 2030"), null, en, today)!!
        assertEquals(LocalDate.of(2030, 10, 17), suggestion.date)
        assertTrue(suggestion.fromKeyword)
    }

    @Test
    fun theLatestExpiryDateIsSuggestedWhenSeveralAreWritten() {
        val lines = listOf("Valid until 2028-05-01", "Expires 2031-05-01")
        assertEquals(LocalDate.of(2031, 5, 1), ExpirySuggester.suggest(lines, null, en, today)!!.date)
    }

    @Test
    fun aDateOnALineThatNamesNoExpiryIsNotSuggested() {
        assertNull(ExpirySuggester.suggest(listOf("Issued 17 Oct 2030"), null, en, today))
    }

    @Test
    fun anExpiryLineWinsOverAnyOtherDateOnThePage() {
        val lines = listOf("Issued 2029-01-01", "Valid until 2027-06-30")
        assertEquals(LocalDate.of(2027, 6, 30), ExpirySuggester.suggest(lines, null, en, today)!!.date)
    }

    @Test
    fun theTranslationsOfTheExpiryWordsAreRead() {
        val german = Locale.GERMANY
        assertEquals(
            LocalDate.of(2030, 3, 4),
            ExpirySuggester.suggest(listOf("Gültig bis 04.03.2030"), null, german, today)!!.date,
        )
        val french = Locale.FRANCE
        assertEquals(
            LocalDate.of(2031, 1, 9),
            ExpirySuggester.suggest(listOf("Date d'expiration 09/01/2031"), null, french, today)!!.date,
        )
        assertEquals(
            LocalDate.of(2029, 12, 31),
            ExpirySuggester.suggest(listOf("Vence el 31 de diciembre de 2029"), null, Locale("es", "ES"), today)!!.date,
        )
    }

    @Test
    fun theKeywordMatchIgnoresCase() {
        assertTrue(ExpirySuggester.isExpiryLine("VALID UNTIL 2030"))
        assertTrue(ExpirySuggester.isExpiryLine("Gültig Bis 2030"))
        assertFalse(ExpirySuggester.isExpiryLine("Reference 2030"))
    }

    @Test
    fun withNoExpiryLineTheDocumentsOwnFutureDateIsSuggestedAsAFallback() {
        val suggestion = ExpirySuggester.suggest(listOf("Lease 2026"), LocalDate.of(2027, 1, 1), en, today)!!
        assertEquals(LocalDate.of(2027, 1, 1), suggestion.date)
        assertFalse(suggestion.fromKeyword)
    }

    @Test
    fun aPastExtractedDateIsAnIssueDateAndIsNeverSuggested() {
        assertNull(ExpirySuggester.suggest(listOf("Hello"), LocalDate.of(2020, 1, 1), en, today))
    }

    @Test
    fun aDateOfTodayIsNotAFutureDate() {
        assertNull(ExpirySuggester.suggest(listOf("Hello"), today, en, today))
    }

    @Test
    fun aKeywordDateBeatsTheFallback() {
        val suggestion = ExpirySuggester.suggest(
            listOf("Valid until 2030-02-02"),
            LocalDate.of(2040, 1, 1),
            en,
            today,
        )!!
        assertEquals(LocalDate.of(2030, 2, 2), suggestion.date)
        assertTrue(suggestion.fromKeyword)
    }

    @Test
    fun noTextAndNoDateGivesNoSuggestion() {
        assertNull(ExpirySuggester.suggest(emptyList(), null, en, today))
    }

    @Test
    fun theSuggestionKeepsTheTextItWasReadFrom() {
        val suggestion = ExpirySuggester.suggest(listOf("Expires 2032-07-07"), null, en, today)!!
        assertTrue(suggestion.literal.contains("2032-07-07"))
    }
}
