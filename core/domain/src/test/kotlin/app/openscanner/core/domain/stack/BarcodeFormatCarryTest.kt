// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The symbology the reader reports travels with its code, from the page to the document's label (FR-LIB-016, schema 15). */
class BarcodeFormatCarryTest {
    @Test
    fun aReadCodeKeepsTheSymbologyTheReaderReportedForIt() {
        val reading = SeparatorReader.read(listOf("MEMBER-00421"), formats = mapOf("MEMBER-00421" to "QR_CODE"))
        assertEquals("MEMBER-00421", reading.barcode)
        assertEquals("QR_CODE", reading.barcodeFormat)
    }

    @Test
    fun aCodeWithNoReportedSymbologyHasNoFormat() {
        val reading = SeparatorReader.read(listOf("4006381333931"))
        assertEquals("4006381333931", reading.barcode)
        assertNull(reading.barcodeFormat)
    }

    @Test
    fun theFormatIsLookedUpByTheTrimmedText() {
        val reading = SeparatorReader.read(listOf("  4006381333931 "), formats = mapOf("  4006381333931 " to "EAN_13"))
        assertEquals("4006381333931", reading.barcode)
        assertEquals("EAN_13", reading.barcodeFormat)
    }

    @Test
    fun aSeparatorsCodeIsNotAFormatBearingBarcode() {
        val reading = SeparatorReader.read(listOf("OS:SEP"), formats = mapOf("OS:SEP" to "QR_CODE"))
        assertNull(reading.barcode)
        assertNull(reading.barcodeFormat)
    }

    @Test
    fun aDocumentsGroupCarriesTheFormatOfItsFirstCode() {
        val pages = listOf(
            "a" to PageReading(barcode = "INV-1", barcodeFormat = "CODE_128"),
            "b" to PageReading(barcode = "INV-2", barcodeFormat = "QR_CODE"),
        )
        val groups = SessionSplit.split(pages)
        assertEquals("INV-1", groups.single().barcode)
        assertEquals("CODE_128", groups.single().barcodeFormat)
    }

    @Test
    fun aSeparatorsCodeLabelsTheGroupAfterItWithItsFormat() {
        val pages = listOf(
            "sep" to PageReading(separator = true, barcode = "BOX-9", barcodeFormat = "QR_CODE"),
            "a" to PageReading(),
        )
        val group = SessionSplit.split(pages).single()
        assertEquals("BOX-9", group.barcode)
        assertEquals("QR_CODE", group.barcodeFormat)
    }

    @Test
    fun aGroupWithNoCodeHasNoFormat() {
        val group = SessionSplit.split(listOf("a" to PageReading())).single()
        assertNull(group.barcode)
        assertNull(group.barcodeFormat)
    }
}
