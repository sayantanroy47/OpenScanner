// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import app.openscanner.core.domain.importing.ImportFormat
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class MigrationPlannerTest {
    private val zone: ZoneId = ZoneId.of("UTC")

    /** The words the app supplies, reduced to the ones these tests can read. */
    private val labels = object : MigrationLabels {
        override fun fallbackTitle(app: ScanApp, date: String): String = "${app.label} scan $date"
        override fun plainTitle(): String = "Imported scan"
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun file(
        folder: String,
        name: String,
        format: ImportFormat = ImportFormat.JPEG,
        modified: Long = 1_000L,
        size: Long = 10L,
    ) = ScannedFile(folder, name, "loc:$folder/$name", size, modified, format)

    private fun plan(vararg files: ScannedFile) = MigrationPlanner.plan(files.toList(), zone, labels)

    @Test
    fun eachPdfIsItsOwnDocumentNamedFromItsName() {
        val plan = plan(
            file("", "CamScanner 10-12-2025 14.32.pdf", ImportFormat.PDF),
            file("", "Invoice March.pdf", ImportFormat.PDF, modified = 5_000L),
        )
        assertThat(plan.items).hasSize(2)
        val dated = plan.items.single { it.app == ScanApp.CAMSCANNER.name }
        assertThat(dated.kind).isEqualTo(ItemKind.PDF)
        assertThat(dated.title).isEqualTo("CamScanner scan 2025-10-12")
        assertThat(dated.createdAtMillis).isEqualTo(at(2025, 10, 12, 14, 32))
        assertThat(dated.files.single().name).isEqualTo("CamScanner 10-12-2025 14.32.pdf")

        val plain = plan.items.single { it.app == ScanApp.UNKNOWN.name }
        assertThat(plain.title).isEqualTo("Invoice March")
        assertThat(plain.createdAtMillis).isEqualTo(5_000L)
    }

    @Test
    fun aPlainNameIsItsOwnTitleEvenWhenItIsADate() {
        val plan = plan(file("", "2025-01-02.pdf", ImportFormat.PDF, modified = 77L))
        assertThat(plan.items.single().title).isEqualTo("2025-01-02")
        assertThat(plan.items.single().createdAtMillis).isEqualTo(77L)
    }

    @Test
    fun aNameWithNothingLeftUsesTheGenericTitle() {
        val plan = plan(file("", ".pdf", ImportFormat.PDF))
        assertThat(plan.items.single().title).isEqualTo("Imported scan")
    }

    @Test
    fun picturesOfOneFolderAreOneDocumentInNameOrder() {
        val plan = plan(
            file("Genius Scan 2025-10-12 14.32", "IMG_10.jpg"),
            file("Genius Scan 2025-10-12 14.32", "IMG_2.jpg"),
            file("Genius Scan 2025-10-12 14.32", "IMG_1.jpg"),
        )
        assertThat(plan.items).hasSize(1)
        val scan = plan.items.single()
        assertThat(scan.kind).isEqualTo(ItemKind.PICTURES)
        assertThat(scan.files.map { it.name }).containsExactly("IMG_1.jpg", "IMG_2.jpg", "IMG_10.jpg").inOrder()
        assertThat(scan.title).isEqualTo("Genius Scan scan 2025-10-12")
        assertThat(scan.createdAtMillis).isEqualTo(at(2025, 10, 12, 14, 32))
    }

    @Test
    fun aFolderWithoutADateIsTitledByItsNameAndDatedByItsEarliestFile() {
        val plan = plan(
            file("Receipts", "b.jpg", modified = 9_000L),
            file("Receipts", "a.jpg", modified = 4_000L),
        )
        val receipts = plan.items.single()
        assertThat(receipts.title).isEqualTo("Receipts")
        assertThat(receipts.createdAtMillis).isEqualTo(4_000L)
    }

    @Test
    fun rootPicturesWithNoSharedStampAreADocumentEachNotOneLongScan() {
        val plan = plan(file("", "IMG_1.jpg"), file("", "IMG_2.jpg"), file("", "IMG_3.jpg"))
        assertThat(plan.items).hasSize(3)
        assertThat(plan.items.all { it.files.size == 1 }).isTrue()
    }

    @Test
    fun rootPicturesThatShareADatedStampAreOneScan() {
        val plan = plan(
            file("", "Genius Scan 2025-10-12 14.32 (2).jpg"),
            file("", "Genius Scan 2025-10-12 14.32 (1).jpg"),
            file("", "IMG_9.jpg"),
        )
        assertThat(plan.items).hasSize(2)
        val scan = plan.items.single { it.files.size == 2 }
        assertThat(scan.files.map { it.name })
            .containsExactly("Genius Scan 2025-10-12 14.32 (1).jpg", "Genius Scan 2025-10-12 14.32 (2).jpg").inOrder()
    }

    @Test
    fun aScanStampDropsThePageCounterAndKeepsTheTime() {
        val stamp = MigrationPlanner.scanStamp("Genius Scan 2025-10-12 14.32 (2).jpg", zone)
        assertThat(stamp).isEqualTo(MigrationPlanner.scanStamp("Genius Scan 2025-10-12 14.32 (3).jpg", zone))
        assertThat(MigrationPlanner.scanStamp("IMG_1.jpg", zone)).isNull()
        // A dot is part of a time, not a page counter: a scan at 14.32.12 is not the 14.32 scan.
        assertThat(MigrationPlanner.scanStamp("Genius Scan 2025-10-12 14.32.12.jpg", zone))
            .isNotEqualTo(MigrationPlanner.scanStamp("Genius Scan 2025-10-12 14.32 (1).jpg", zone))
    }

    @Test
    fun aDayInADateOnlyNameIsNotAPageCounter() {
        // "Scan 2025-10-12" ends in a day; the day must not be read as a page counter, or two days of a month become one scan.
        val plan = plan(file("", "Scan 2025-10-12.jpg"), file("", "Scan 2025-10-13.jpg"))
        assertThat(plan.items).hasSize(2)
        assertThat(MigrationPlanner.scanStamp("Scan 2025-10-12 (2).jpg", zone))
            .isEqualTo(MigrationPlanner.scanStamp("Scan 2025-10-12.jpg", zone))
    }

    @Test
    fun aSingleRootPictureIsTitledByItsOwnName() {
        val plan = plan(file("", "CamScanner 10-12-2025 14.32.jpg"))
        val item = plan.items.single()
        assertThat(item.title).isEqualTo("CamScanner scan 2025-10-12")
        assertThat(item.createdAtMillis).isEqualTo(at(2025, 10, 12, 14, 32))
    }

    @Test
    fun formatsOtherThanPdfAndThePictureTypesAreSkippedAndListed() {
        val plan = plan(
            file("", "notes.txt", ImportFormat.UNKNOWN),
            file("Old", "scan.tif", ImportFormat.TIFF),
            file("", "photo.heic", ImportFormat.HEIC),
            file("", "clip.gif", ImportFormat.GIF),
        )
        assertThat(plan.items).isEmpty()
        assertThat(plan.skipped.map { it.name }).containsExactly("notes.txt", "scan.tif", "photo.heic", "clip.gif")
        assertThat(plan.skipped.map { it.reason }.toSet()).containsExactly(SkipReason.UNSUPPORTED_FORMAT)
        assertThat(plan.skipped.single { it.name == "scan.tif" }.folder).isEqualTo("Old")
    }

    @Test
    fun webpAndPngAreTakenAsPictures() {
        val plan = plan(file("Scan", "a.png", ImportFormat.PNG), file("Scan", "b.webp", ImportFormat.WEBP))
        assertThat(plan.items.single().files).hasSize(2)
        assertThat(plan.skipped).isEmpty()
    }

    @Test
    fun theAppMostItemsCameFromIsTheDominantOne() {
        val plan = plan(
            file("", "CamScanner 10-12-2025 14.32.pdf", ImportFormat.PDF),
            file("", "CamScanner 11-12-2025 14.32.pdf", ImportFormat.PDF),
            file("", "Adobe Scan 12 Oct 2025.pdf", ImportFormat.PDF),
        )
        assertThat(plan.app).isEqualTo(ScanApp.CAMSCANNER.name)
    }

    @Test
    fun appsTiedForTheMostItemsMakeTheAppUnknown() {
        // One scan each from three apps is not one app's export: it is filed under the generic name, not the first app's.
        val plan = plan(
            file("", "CamScanner 10-12-2025 14.32.pdf", ImportFormat.PDF),
            file("", "Adobe Scan 12 Oct 2025.pdf", ImportFormat.PDF),
            file("", "Genius Scan 2025-10-12 14.32.pdf", ImportFormat.PDF),
        )
        assertThat(plan.app).isEqualTo(ScanApp.UNKNOWN.name)
    }

    @Test
    fun noRecognisedAppMakesTheAppUnknown() {
        assertThat(plan(file("", "a.pdf", ImportFormat.PDF)).app).isEqualTo(ScanApp.UNKNOWN.name)
    }

    @Test
    fun itemsComeInDateOrderWithStableIds() {
        // CamScanner's dashed date is month first, so 10-01-2025 is 1 October and 12-01-2025 is 1 December.
        val plan = plan(
            file("", "CamScanner 12-01-2025 10.00.pdf", ImportFormat.PDF),
            file("", "CamScanner 10-01-2025 10.00.pdf", ImportFormat.PDF),
        )
        assertThat(plan.items.map { it.id }).containsExactly("item-0001", "item-0002").inOrder()
        assertThat(plan.items.map { it.createdAtMillis }).isInOrder()
        assertThat(plan.items.first().createdAtMillis).isEqualTo(at(2025, 10, 1, 10, 0))
    }

    @Test
    fun summaryCountsEachKindAndTheBytes() {
        val plan = plan(
            file("", "CamScanner 10-12-2025 14.32.pdf", ImportFormat.PDF, size = 100L),
            file("Pages", "1.jpg", size = 20L),
            file("Pages", "2.jpg", size = 30L),
            file("", "readme.txt", ImportFormat.UNKNOWN, size = 5L),
        )
        val summary = plan.summary()
        assertThat(summary.app).isEqualTo(ScanApp.CAMSCANNER)
        assertThat(summary.pdfDocuments).isEqualTo(1)
        assertThat(summary.scannedDocuments).isEqualTo(1)
        assertThat(summary.pictures).isEqualTo(2)
        assertThat(summary.bytes).isEqualTo(150L)
        assertThat(summary.skipped).isEqualTo(1)
    }

    @Test
    fun naturalOrderComparesNumbersByValue() {
        assertThat(NaturalOrder.compare("IMG_2", "IMG_10")).isLessThan(0)
        assertThat(NaturalOrder.compare("Scan 9", "Scan 10")).isLessThan(0)
        assertThat(NaturalOrder.compare("a2", "a02")).isNotEqualTo(0)
        assertThat(NaturalOrder.compare("Abc", "abc")).isEqualTo(0)
        assertThat(NaturalOrder.compare("page", "page 1")).isLessThan(0)
        // An Arabic-Indic digit is text here: the chunk is ordered as text, not as the number 30 against 9.
        assertThat(NaturalOrder.compare("\u0663\u0660 y", "\u0669 x")).isLessThan(0)
    }
}
