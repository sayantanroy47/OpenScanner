// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ScanNameParserTest {
    private val zone: ZoneId = ZoneId.of("UTC")

    private fun at(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun parse(name: String): ScanName = ScanNameParser.parse(name, zone)

    // CamScanner

    @Test
    fun camScannerDashedDateIsMonthFirst() {
        val name = parse("CamScanner 10-12-2025 14.32")
        assertThat(name.app).isEqualTo(ScanApp.CAMSCANNER)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32))
        assertThat(name.remainder).isEmpty()
    }

    @Test
    fun camScannerYearFirstWithSeconds() {
        val name = parse("CamScanner 2025-10-12 14.32.05")
        assertThat(name.app).isEqualTo(ScanApp.CAMSCANNER)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32, 5))
    }

    @Test
    fun camScannerCompactWithUnderscore() {
        val name = parse("CamScanner_20251012_143205")
        assertThat(name.app).isEqualTo(ScanApp.CAMSCANNER)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32, 5))
    }

    @Test
    fun camScannerReadsDayFirstWhenTheFirstNumberCannotBeAMonth() {
        assertThat(parse("CamScanner 25-12-2025 14.32").datedAtMillis).isEqualTo(at(2025, 12, 25, 14, 32))
    }

    @Test
    fun camScannerMonthFirstWhenBothNumbersCouldBeEither() {
        assertThat(parse("CamScanner 03-04-2025 09.00").datedAtMillis).isEqualTo(at(2025, 3, 4, 9, 0))
    }

    @Test
    fun camScannerInvalidDateKeepsTheAppButNoDate() {
        val name = parse("CamScanner 13-45-2025 14.32")
        assertThat(name.app).isEqualTo(ScanApp.CAMSCANNER)
        assertThat(name.datedAtMillis).isNull()
    }

    @Test
    fun camScannerInvalidTimeIsNoDate() {
        assertThat(parse("CamScanner 2025-10-12 25.61").datedAtMillis).isNull()
    }

    @Test
    fun extensionDoesNotChangeTheReading() {
        val plain = parse("CamScanner 10-12-2025 14.32")
        assertThat(parse("CamScanner 10-12-2025 14.32.pdf")).isEqualTo(plain)
        assertThat(parse("CamScanner 10-12-2025 14.32.JPG")).isEqualTo(plain)
    }

    // Adobe Scan

    @Test
    fun adobeScanNamedDay() {
        val name = parse("Adobe Scan 12 Oct 2025")
        assertThat(name.app).isEqualTo(ScanApp.ADOBE_SCAN)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12))
        assertThat(name.remainder).isEmpty()
    }

    @Test
    fun adobeScanCounterIsNotPartOfTheTitle() {
        val name = parse("Adobe Scan 12 Oct 2025 (1)")
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12))
        assertThat(name.remainder).isEmpty()
    }

    @Test
    fun adobeScanFullAndShortMonthNames() {
        assertThat(parse("Adobe Scan 5 September 2025").datedAtMillis).isEqualTo(at(2025, 9, 5))
        assertThat(parse("Adobe Scan 5 Sept 2025").datedAtMillis).isEqualTo(at(2025, 9, 5))
        assertThat(parse("Adobe Scan 5 Sep 2025").datedAtMillis).isEqualTo(at(2025, 9, 5))
    }

    @Test
    fun adobeScanNotAMonthIsNoDateButStillAdobe() {
        val name = parse("Adobe Scan 5 Smarch 2025")
        assertThat(name.app).isEqualTo(ScanApp.ADOBE_SCAN)
        assertThat(name.datedAtMillis).isNull()
    }

    // Genius Scan

    @Test
    fun geniusScanYearFirst() {
        val name = parse("Genius Scan 2025-10-12 14.32")
        assertThat(name.app).isEqualTo(ScanApp.GENIUS_SCAN)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32))
    }

    @Test
    fun bareScanIsGeniusScanWithANumericDate() {
        val name = parse("Scan 2025-10-12 14.32.05")
        assertThat(name.app).isEqualTo(ScanApp.GENIUS_SCAN)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32, 5))
    }

    @Test
    fun geniusScanCompact() {
        val name = parse("GeniusScan_20251012_143205")
        assertThat(name.app).isEqualTo(ScanApp.GENIUS_SCAN)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32, 5))
    }

    @Test
    fun geniusScanWithoutTimeIsMidnight() {
        assertThat(parse("Genius Scan 2025-10-12").datedAtMillis).isEqualTo(at(2025, 10, 12))
    }

    @Test
    fun geniusScanInvalidCalendarDateIsNoDate() {
        val name = parse("Genius Scan 2025-02-30 10.00")
        assertThat(name.app).isEqualTo(ScanApp.GENIUS_SCAN)
        assertThat(name.datedAtMillis).isNull()
    }

    @Test
    fun bareScanWithANamedDateIsNotGeniusScan() {
        val name = parse("Scan 12 Oct 2025")
        assertThat(name.app).isEqualTo(ScanApp.UNKNOWN)
        assertThat(name.remainder).isEqualTo("Scan 12 Oct 2025")
    }

    @Test
    fun aPersonsOwnFileWithScanInItsNameIsNotCreditedToAnApp() {
        // "Scan" is Genius Scan's default name only at the start; a file that merely contains it is the person's own.
        val name = parse("Passport Scan 2024-05-01")
        assertThat(name.app).isEqualTo(ScanApp.UNKNOWN)
    }

    // Lens

    @Test
    fun officeLensCompactWithDash() {
        val name = parse("Office Lens 20251012-143200")
        assertThat(name.app).isEqualTo(ScanApp.LENS)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32, 0))
    }

    @Test
    fun lensYearFirst() {
        val name = parse("Lens 2025-10-12 14.32")
        assertThat(name.app).isEqualTo(ScanApp.LENS)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32))
    }

    @Test
    fun microsoftLensUnderscoreCompact() {
        val name = parse("Microsoft Lens 20251012_143200")
        assertThat(name.app).isEqualTo(ScanApp.LENS)
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32, 0))
    }

    // Titles around the date

    @Test
    fun textBeforeTheStampIsTheTitle() {
        assertThat(parse("Invoice CamScanner 10-12-2025 14.32").remainder).isEqualTo("Invoice")
    }

    @Test
    fun textAfterTheStampIsTheTitleWithSeparatorsTrimmed() {
        assertThat(parse("CamScanner 10-12-2025 14.32 - Rent").remainder).isEqualTo("Rent")
    }

    @Test
    fun underscoresInAnAppNameTitleBecomeSpaces() {
        assertThat(parse("Adobe Scan 12 Oct 2025 Passport_scan").remainder).isEqualTo("Passport scan")
    }

    @Test
    fun trailingCounterAfterTheTitleIsRemoved() {
        assertThat(parse("CamScanner 10-12-2025 14.32 Invoice (2)").remainder).isEqualTo("Invoice")
    }

    @Test
    fun underscoreCounterAfterTheStampIsNotATitle() {
        // CamScanner's second picture is "14.32_1": the counter is not the title "1", and the title falls back to the app's.
        val name = parse("CamScanner 10-12-2025 14.32_1.jpg")
        assertThat(name.remainder).isEmpty()
        assertThat(name.datedAtMillis).isEqualTo(at(2025, 10, 12, 14, 32))
    }

    // Plain names

    @Test
    fun plainNameKeepsItsTitleWithoutExtension() {
        val name = parse("Invoice March.pdf")
        assertThat(name.app).isEqualTo(ScanApp.UNKNOWN)
        assertThat(name.remainder).isEqualTo("Invoice March")
        assertThat(name.datedAtMillis).isNull()
    }

    @Test
    fun cameraNameIsAPlainName() {
        val name = parse("IMG_0001.jpg")
        assertThat(name.app).isEqualTo(ScanApp.UNKNOWN)
        assertThat(name.remainder).isEqualTo("IMG_0001")
    }

    @Test
    fun scanWordWithoutADateIsPlain() {
        val name = parse("Scan of the lease.pdf")
        assertThat(name.app).isEqualTo(ScanApp.UNKNOWN)
        assertThat(name.remainder).isEqualTo("Scan of the lease")
    }

    @Test
    fun nameThatIsOnlySeparatorsHasNoRemainder() {
        assertThat(parse("CamScanner 10-12-2025 14.32 -").remainder).isEmpty()
    }
}
