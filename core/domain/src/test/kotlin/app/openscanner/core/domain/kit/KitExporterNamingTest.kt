// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.kit

import org.junit.Assert.assertEquals
import org.junit.Test

/** The names the kit's ZIP gives its files, which is the order the application asks for (FR-LIB-017). */
class KitExporterNamingTest {
    @Test
    fun theFirstLineIsNumberedOneAndKeepsItsLabel() {
        assertEquals("01 Passport photo.pdf", KitExporter.entryName(0, "Passport photo"))
    }

    @Test
    fun theNumbersStayInChecklistOrderPastNine() {
        assertEquals("10 Visa form.pdf", KitExporter.entryName(9, "Visa form"))
        assertEquals("12 Bank statement.pdf", KitExporter.entryName(11, "Bank statement"))
    }

    @Test
    fun aPartOfASplitDocumentKeepsItsOwnName() {
        assertEquals("03 Lease (2 of 3).pdf", KitExporter.entryName(2, "Lease (2 of 3)"))
    }

    @Test
    fun aLabelWithPathSeparatorsStaysOneFileName() {
        // A slash in a label would make a folder in the archive, and ".." would climb out of the kit's folder when it is unzipped.
        assertEquals("01 ID Passport.pdf", KitExporter.entryName(0, "ID / Passport"))
        assertEquals("01 .. x.pdf", KitExporter.entryName(0, "../x"))
    }
}
