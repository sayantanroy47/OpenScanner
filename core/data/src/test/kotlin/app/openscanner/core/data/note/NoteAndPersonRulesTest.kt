// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.note

import app.openscanner.core.data.people.PersonName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The words a note holds and the names an entity takes (FR-LIB-014, FR-LIB-015). */
class NoteAndPersonRulesTest {
    @Test
    fun aNoteKeepsItsWordsWithTheEndsTrimmed() {
        assertEquals("Call the bank Monday", NoteText.clean("  Call the bank Monday \n"))
    }

    @Test
    fun aBlankNoteIsRefused() {
        assertNull(NoteText.clean("   \n\t "))
    }

    @Test
    fun aNoteAtTheLimitIsKeptAndOneOverIsRefused() {
        assertEquals(NoteText.MAX_LENGTH, NoteText.clean("x".repeat(NoteText.MAX_LENGTH))?.length)
        assertNull(NoteText.clean("x".repeat(NoteText.MAX_LENGTH + 1)))
    }

    @Test
    fun aMultilineNoteKeepsItsLineBreaks() {
        assertEquals("first\nsecond", NoteText.clean("first\nsecond"))
    }

    @Test
    fun aNameIsTrimmedAndItsSpacesCollapse() {
        assertEquals("Ana Rao", PersonName.clean("  Ana    Rao "))
    }

    @Test
    fun aBlankNameIsRefused() {
        assertNull(PersonName.clean("  "))
    }

    @Test
    fun aNameLongerThanTheLimitIsRefused() {
        assertNull(PersonName.clean("n".repeat(PersonName.MAX_LENGTH + 1)))
        assertEquals(PersonName.MAX_LENGTH, PersonName.clean("n".repeat(PersonName.MAX_LENGTH))?.length)
    }
}
