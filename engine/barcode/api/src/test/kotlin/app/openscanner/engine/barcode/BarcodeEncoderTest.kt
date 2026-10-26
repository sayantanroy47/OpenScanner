// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Re-drawing a read code (FR-LIB-016): the format a text fits, the retail check digits, and the refusals that keep a broken picture from
 * being shown in place of the text.
 */
class BarcodeEncoderTest {
    @Test
    fun aRetailNumberWithAValidCheckDigitIsDrawnAsEan13() {
        assertEquals(EncodableFormat.EAN_13, BarcodeEncoder.formatFor("4006381333931"))
    }

    @Test
    fun aThirteenDigitNumberWithAWrongCheckDigitIsDrawnAsText() {
        assertEquals(EncodableFormat.CODE_128, BarcodeEncoder.formatFor("4006381333932"))
    }

    @Test
    fun aValidTwelveDigitNumberIsDrawnAsUpcA() {
        assertEquals(EncodableFormat.UPC_A, BarcodeEncoder.formatFor("036000291452"))
    }

    @Test
    fun aValidEightDigitNumberIsDrawnAsEan8() {
        assertEquals(EncodableFormat.EAN_8, BarcodeEncoder.formatFor("96385074"))
    }

    @Test
    fun otherPrintableTextIsDrawnAsCode128() {
        assertEquals(EncodableFormat.CODE_128, BarcodeEncoder.formatFor("MEMBER-00421"))
        assertEquals(EncodableFormat.CODE_128, BarcodeEncoder.formatFor("12345"))
    }

    @Test
    fun aLongOrNonAsciiTextIsDrawnAsQr() {
        assertEquals(EncodableFormat.QR_CODE, BarcodeEncoder.formatFor("héllo wörld"))
        assertEquals(EncodableFormat.QR_CODE, BarcodeEncoder.formatFor("x".repeat(BarcodeEncoder.CODE_128_MAX_LENGTH + 1)))
    }

    @Test
    fun aBlankTextIsDrawnAsQrBecauseNothingElseFits() {
        assertEquals(EncodableFormat.QR_CODE, BarcodeEncoder.formatFor("   "))
    }

    @Test
    fun surroundingSpacesDoNotChangeTheChosenFormat() {
        assertEquals(EncodableFormat.EAN_13, BarcodeEncoder.formatFor(" 4006381333931 "))
    }

    @Test
    fun aRetailNumberWithSpacesAroundItIsStillDrawn() {
        // The format is chosen from the trimmed digits, so the drawing must use the same ones: the writer refuses 14 characters.
        assertNotNull(BarcodeEncoder.encode(" 4006381333931 ", EncodableFormat.EAN_13))
        assertNotNull(BarcodeEncoder.encodeAuto("4006381333931 "))
    }

    @Test
    fun aQrCodeIsAGridThatIsAsWideAsItIsTall() {
        val grid = BarcodeEncoder.encode("https://example.org/card/42", EncodableFormat.QR_CODE)
        assertNotNull(grid)
        assertEquals(grid!!.width, grid.height)
        assertTrue(grid.width > 20)
    }

    @Test
    fun aCode128GridHasDarkBarsAndLightSpaces() {
        val grid = BarcodeEncoder.encode("MEMBER-00421", EncodableFormat.CODE_128)!!
        var dark = 0
        var light = 0
        for (y in 0 until grid.height) {
            for (x in 0 until grid.width) {
                if (grid.isDark(x, y)) dark++ else light++
            }
        }
        assertTrue(dark > 0)
        assertTrue(light > 0)
    }

    @Test
    fun anEanGridHasOneRowOfModulesRatherThanASquare() {
        val grid = BarcodeEncoder.encode("4006381333931", EncodableFormat.EAN_13)!!
        assertTrue(grid.width > grid.height)
    }

    @Test
    fun anEmptyTextIsNotDrawn() {
        assertNull(BarcodeEncoder.encode("", EncodableFormat.QR_CODE))
    }

    @Test
    fun aTextTheChosenWriterRefusesIsNotDrawn() {
        assertNull(BarcodeEncoder.encode("ABC", EncodableFormat.EAN_13))
    }

    @Test
    fun encodeAutoPairsTheFormatWithItsGrid() {
        val (format, grid) = BarcodeEncoder.encodeAuto("4006381333931")!!
        assertEquals(EncodableFormat.EAN_13, format)
        assertTrue(grid.width > 0 && grid.height > 0)
    }

    @Test
    fun aGridMustHaveAPositiveSizeThatMatchesItsModules() {
        val failed = runCatching { BarcodeGrid(0, 1, BooleanArray(0)) }.isFailure
        assertTrue(failed)
        val mismatched = runCatching { BarcodeGrid(2, 2, BooleanArray(3)) }.isFailure
        assertTrue(mismatched)
    }

    @Test
    fun aGridReportsEachModuleByPosition() {
        val grid = BarcodeGrid(2, 2, booleanArrayOf(true, false, false, true))
        assertTrue(grid.isDark(0, 0))
        assertTrue(!grid.isDark(1, 0))
        assertTrue(!grid.isDark(0, 1))
        assertTrue(grid.isDark(1, 1))
    }

    @Test
    fun theEan13CheckDigitIsWorkedOutFromTheTwelveBeforeIt() {
        assertTrue(EanChecksum.ean13("4006381333931"))
        assertTrue(!EanChecksum.ean13("4006381333930"))
    }

    @Test
    fun theUpcACheckDigitIsWorkedOutFromTheElevenBeforeIt() {
        assertTrue(EanChecksum.upcA("036000291452"))
        assertTrue(!EanChecksum.upcA("036000291453"))
    }

    @Test
    fun theEan8CheckDigitIsWorkedOutFromTheSevenBeforeIt() {
        assertTrue(EanChecksum.ean8("96385074"))
        assertTrue(!EanChecksum.ean8("96385075"))
    }

    @Test
    fun aTooShortNumberHasNoCheckDigitToMatch() {
        assertTrue(!EanChecksum.ean8("1"))
        assertTrue(!EanChecksum.ean13(""))
    }
}
