// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The names of the partial files a folder save writes first, and which of them a later save may remove (FR-SND-003). Only the exact
 * pattern the saver writes is ours; anything else in the person's folder is left alone.
 */
class FolderSaverPartialNamesTest {
    private val hour = FolderSaver.PARTIAL_STALE_MILLIS
    private val now = 10_000_000_000L

    @Test
    fun `a partial name is the file's own name, hidden, with the partial suffix`() {
        assertEquals(".Scan.pdf.partial", FolderSaver.partialNameOf("Scan.pdf"))
        assertTrue(FolderSaver.isPartialName(FolderSaver.partialNameOf("Scan.pdf")))
        assertTrue(FolderSaver.isPartialName(FolderSaver.partialNameOf("trip")))
    }

    @Test
    fun `names the saver does not write are not partial files`() {
        assertFalse(FolderSaver.isPartialName("Scan.pdf.partial"))
        assertFalse(FolderSaver.isPartialName(".Scan.pdf"))
        assertFalse(FolderSaver.isPartialName(".partial"))
        assertFalse(FolderSaver.isPartialName("..partial"))
        assertFalse(FolderSaver.isPartialName(".Scan.pdf.partials"))
        assertFalse(FolderSaver.isPartialName(".x/y.partial"))
        assertFalse(FolderSaver.isPartialName(".x\\y.partial"))
        assertFalse(FolderSaver.isPartialName(""))
    }

    @Test
    fun `a partial file is stale only after an hour without a change`() {
        val name = FolderSaver.partialNameOf("Scan.pdf")

        assertFalse(FolderSaver.isStalePartial(name, now - hour, now))
        assertTrue(FolderSaver.isStalePartial(name, now - hour - 1, now))
    }

    @Test
    fun `a partial file whose age is not known is kept, and so is a file the saver did not write`() {
        assertFalse(FolderSaver.isStalePartial(FolderSaver.partialNameOf("Scan.pdf"), 0L, now))
        assertFalse(FolderSaver.isStalePartial("Scan.pdf", now - 2 * hour, now))
        assertFalse(FolderSaver.isStalePartial(".hidden-note.txt", now - 2 * hour, now))
    }
}
