// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * LibreOffice opens and converts what the writers make (M1 1.22-03, the plan's interop test).
 *
 * Runs `soffice --headless --convert-to csv` over the workbook and reads the CSV back. It needs LibreOffice, which a CI image
 * installs and a developer machine may not have: the test says so and skips (an `Assume`) when no `soffice` is found, rather
 * than failing a build for a tool that is absent. Point `OPENSCANNER_SOFFICE` at the executable to use a particular one.
 */
class LibreOfficeInteropTest {
    private fun soffice(): File? {
        val candidates = listOfNotNull(
            System.getenv("OPENSCANNER_SOFFICE"),
            "C:/Program Files/LibreOffice/program/soffice.exe",
            "C:/Program Files (x86)/LibreOffice/program/soffice.exe",
            "/usr/bin/soffice",
            "/usr/lib/libreoffice/program/soffice",
            "/Applications/LibreOffice.app/Contents/MacOS/soffice",
        )
        return candidates.map(::File).firstOrNull { it.isFile }
    }

    @Test
    fun libreoffice_opens_the_workbook_and_the_values_come_out_as_written() {
        val office = soffice()
        assumeTrue("LibreOffice is not installed here", office != null)
        val dir = File.createTempFile("office", "").apply {
            delete()
            mkdirs()
        }
        try {
            val book = File(dir, "table.xlsx")
            book.writeBytes(
                XlsxWriter.write(
                    listOf(
                        Sheet(
                            "Receipt",
                            listOf(
                                listOf(Cell.Text("Item"), Cell.Text("Qty"), Cell.Text("Price")),
                                listOf(Cell.Text("Widget, large"), Cell.Number(3.0), Cell.Number(4.5)),
                                listOf(Cell.Text("Café \"Müller\""), Cell.Text("007"), Cell.Text("€ 9")),
                            ),
                            headerRow = true,
                        ),
                    ),
                ),
            )
            val profile = File(dir, "profile").apply { mkdirs() }
            val process = ProcessBuilder(
                office!!.path,
                "-env:UserInstallation=file:///" + profile.absolutePath.replace('\\', '/'),
                "--headless",
                "--convert-to",
                "csv:Text - txt - csv (StarCalc):44,34,76,1",
                "--outdir",
                dir.absolutePath,
                book.absolutePath,
            ).redirectErrorStream(true).start()
            val finished = process.waitFor(LIMIT_SECONDS, TimeUnit.SECONDS)
            assertThat(finished).isTrue()
            val csv = File(dir, "table.csv")
            assertThat(csv.isFile).isTrue()
            val rows = CsvReader.parse(csv.readText(Charsets.UTF_8))

            assertThat(rows).hasSize(3)
            assertThat(rows[0]).containsExactly("Item", "Qty", "Price").inOrder()
            assertThat(rows[1]).containsExactly("Widget, large", "3", "4.5").inOrder()
            assertThat(rows[2]).containsExactly("Café \"Müller\"", "007", "€ 9").inOrder()
        } finally {
            dir.deleteRecursively()
        }
    }

    private companion object {
        const val LIMIT_SECONDS = 180L
    }
}
