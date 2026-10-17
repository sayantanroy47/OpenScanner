// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The stored symbology decides the format when this build can draw it and the text fits it (FR-LIB-016, schema 15). */
class BarcodeEncoderSymbologyTest {
    @Test
    fun aStoredQrCodeIsRedrawnAsQrEvenWhenItsTextLooksLikeAShortCode() {
        assertEquals(EncodableFormat.QR_CODE, BarcodeEncoder.formatFor("MEMBER-00421", Symbology.QR_CODE))
    }

    @Test
    fun aStoredRetailSymbologyIsKeptWhenItsTextFits() {
        assertEquals(EncodableFormat.EAN_13, BarcodeEncoder.formatFor("4006381333931", Symbology.EAN_13))
        assertEquals(EncodableFormat.UPC_A, BarcodeEncoder.formatFor("036000291452", Symbology.UPC_A))
    }

    @Test
    fun aStoredSymbologyWhoseTextDoesNotFitFallsBackToTheShape() {
        assertEquals(EncodableFormat.CODE_128, BarcodeEncoder.formatFor("ABC", Symbology.EAN_13))
    }

    @Test
    fun aSymbologyThisBuildCannotDrawFallsBackToTheShape() {
        assertEquals(EncodableFormat.CODE_128, BarcodeEncoder.formatFor("MEMBER-00421", Symbology.CODE_39))
        assertEquals(EncodableFormat.QR_CODE, BarcodeEncoder.formatFor("héllo", Symbology.DATA_MATRIX))
    }

    @Test
    fun aRowWithoutAStoredSymbologyTakesTheShape() {
        assertEquals(EncodableFormat.EAN_13, BarcodeEncoder.formatFor("4006381333931", null))
    }

    @Test
    fun encodeAutoUsesTheStoredFormatAndPairsItWithItsGrid() {
        val (format, grid) = BarcodeEncoder.encodeAuto("MEMBER-00421", Symbology.QR_CODE)!!
        assertEquals(EncodableFormat.QR_CODE, format)
        assertEquals(grid.width, grid.height)
    }

    @Test
    fun aStoredNameResolvesToItsSymbologyAndAnUnknownOneDoesNot() {
        assertEquals(Symbology.EAN_13, BarcodeEncoder.symbologyNamed("EAN_13"))
        assertNull(BarcodeEncoder.symbologyNamed("SPACE_CODE"))
        assertNull(BarcodeEncoder.symbologyNamed(null))
    }
}
