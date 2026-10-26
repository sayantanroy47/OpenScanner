// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipExtractionTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun extract(
        bytes: ByteArray,
        destination: File,
        limits: ZipLimits = ZipLimits(),
        accept: (String) -> Boolean = { true },
    ): ZipExtractionResult = ZipExtraction.extract(ByteArrayInputStream(bytes), destination, limits, accept)

    @Test
    fun extractsFilesUnderTheirFoldersWithTheirBytes() {
        val destination = File(temp.root, "out")
        val payload = ByteArray(10) { it.toByte() }
        val result = extract(
            zip("Scan/IMG_1.jpg" to payload, "top.pdf" to ByteArray(3) { 7 }),
            destination,
        )
        assertThat(result.files.map { it.path }).containsExactly("Scan/IMG_1.jpg", "top.pdf")
        assertThat(result.skipped).isEmpty()
        assertThat(File(destination, "Scan/IMG_1.jpg").readBytes()).isEqualTo(payload)
        assertThat(result.files.first().sizeBytes).isEqualTo(10L)
    }

    @Test
    fun aNameThatEscapesTheFolderIsNeverWritten() {
        val destination = File(temp.root, "out")
        val result = extract(
            zip("../escape.jpg" to ByteArray(4), "a.jpg" to ByteArray(4), "notes.txt" to ByteArray(4)),
            destination,
            accept = { it.endsWith(".jpg") },
        )
        assertThat(result.files.map { it.path }).containsExactly("a.jpg")
        assertThat(result.skipped).containsExactly(
            SkippedZipEntry("../escape.jpg", ZipSkipReason.UNSAFE_PATH),
            SkippedZipEntry("notes.txt", ZipSkipReason.UNSUPPORTED),
        ).inOrder()
        assertThat(File(temp.root, "escape.jpg").exists()).isFalse()
    }

    @Test
    fun tooManyEntriesRefusesTheWholeZip() {
        val reason = assertThrows(ZipRefusedException::class.java) {
            extract(
                zip("1.jpg" to ByteArray(1), "2.jpg" to ByteArray(1), "3.jpg" to ByteArray(1)),
                File(temp.root, "out"),
                ZipLimits(maxEntries = 2),
            )
        }.reason
        assertThat(reason).isEqualTo(ZipRefusedException.Reason.TOO_MANY_ENTRIES)
    }

    @Test
    fun aTotalAboveTheLimitRefusesTheZip() {
        val reason = assertThrows(ZipRefusedException::class.java) {
            extract(
                zip("1.jpg" to ByteArray(10), "2.jpg" to ByteArray(10)),
                File(temp.root, "out"),
                ZipLimits(maxTotalBytes = 15L),
            )
        }.reason
        assertThat(reason).isEqualTo(ZipRefusedException.Reason.TOO_LARGE)
    }

    @Test
    fun oneFileAboveTheLimitRefusesTheZip() {
        val reason = assertThrows(ZipRefusedException::class.java) {
            extract(
                zip("big.jpg" to ByteArray(10)),
                File(temp.root, "out"),
                ZipLimits(maxEntryBytes = 5L),
            )
        }.reason
        assertThat(reason).isEqualTo(ZipRefusedException.Reason.ENTRY_TOO_LARGE)
    }

    @Test
    fun anEntryThatExpandsFarMoreThanItsCompressedSizeIsRefused() {
        // 300 000 zeros compress to a few hundred bytes: a ratio far above the cap, and above the floor that exempts small files.
        val reason = assertThrows(ZipRefusedException::class.java) {
            extract(
                zip("zeros.jpg" to ByteArray(300_000)),
                File(temp.root, "out"),
                ZipLimits(maxRatio = 10, ratioFloorBytes = 1_000L),
            )
        }.reason
        assertThat(reason).isEqualTo(ZipRefusedException.Reason.RATIO_TOO_HIGH)
    }

    @Test
    fun aSmallFileIsNotJudgedByRatio() {
        val result = extract(
            zip("zeros.jpg" to ByteArray(300_000)),
            File(temp.root, "out"),
            ZipLimits(maxRatio = 10, ratioFloorBytes = 1_000_000L),
        )
        assertThat(result.files).hasSize(1)
    }

    @Test
    fun safePathKeepsOrdinaryNamesAndDropsDotSegments() {
        assertThat(ZipExtraction.safePath("dir/./a.jpg")).isEqualTo("dir/a.jpg")
        assertThat(ZipExtraction.safePath("a//b.jpg")).isEqualTo("a/b.jpg")
        assertThat(ZipExtraction.safePath("Folder\\Page 1.jpg")).isEqualTo("Folder/Page 1.jpg")
    }

    @Test
    fun safePathRefusesEscapesAndSystemNames() {
        assertThat(ZipExtraction.safePath("../x.jpg")).isNull()
        assertThat(ZipExtraction.safePath("a/../../x.jpg")).isNull()
        assertThat(ZipExtraction.safePath("/abs/x.jpg")).isNull()
        assertThat(ZipExtraction.safePath("C:/x.jpg")).isNull()
        assertThat(ZipExtraction.safePath("")).isNull()
    }

    @Test
    fun macMetadataIsRecognisedByItsFolderAndShadowNames() {
        assertThat(ZipExtraction.isMacMetadata("__MACOSX/a.jpg")).isTrue()
        assertThat(ZipExtraction.isMacMetadata("dir/._a.jpg")).isTrue()
        assertThat(ZipExtraction.isMacMetadata("dir/a.jpg")).isFalse()
    }

    @Test
    fun macMetadataEntriesAreDroppedWithoutBeingReportedAsSkipped() {
        val result = extract(
            zip("__MACOSX/a.jpg" to ByteArray(10), "dir/._p.jpg" to ByteArray(10), "p.jpg" to ByteArray(10)),
            File(temp.root, "out"),
        )
        assertThat(result.files.map { it.path }).containsExactly("p.jpg")
        assertThat(result.skipped).isEmpty()
    }
}
